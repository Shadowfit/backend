package com.shadowfit.global.cache;

import com.shadowfit.model.exercise.Category;
import com.shadowfit.model.exercise.Exercise;
import com.shadowfit.model.exercise.ExerciseReference;
import com.shadowfit.repository.exercise.CategoryRepository;
import com.shadowfit.repository.exercise.ExerciseReferenceRepository;
import com.shadowfit.repository.exercise.ExercisesRepository;
import com.shadowfit.service.exercise.AdminExerciseService;
import com.shadowfit.service.exercise.PoseDataService;
import com.shadowfit.service.exercise.ReferenceExtractionStatusService;
import com.shadowfit.dto.admin.AdminReferencePosesDto;
import com.shadowfit.dto.admin.ExerciseUpdateDto;
import com.shadowfit.dto.admin.ThresholdUpdateDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 캐시 무효화({@code @CacheEvict}) 누락을 잡는다 — 자동화 후보 §2-6.
 *
 * <p>종목 정보를 바꾸는 메서드는 {@code @CacheEvict} 를 <b>사람이 기억해서</b> 붙여야 한다. 빠뜨리면
 * 세션 시작 경로({@code findByIdCached})가 최대 1시간(expireAfterWrite) 옛 값 — 분석 지원 여부·임계값 — 을 쓴다.
 * 컴파일도 다른 테스트도 그걸 모른다.
 *
 * <ul>
 *   <li>{@link Structure}: 컨텍스트 없이 리플렉션으로. 캐시 이름이 등록된 것인지, 키의 {@code #이름} 이 실제
 *       파라미터인지(이름이 틀리면 키가 null 이 돼 엉뚱한 항목을 지운다), 관리자 쓰기 메서드마다 무효화가 있는지.</li>
 *   <li>{@link Behavior}: 실제로 캐시를 채운 뒤 쓰기 메서드를 부르면 그 항목이 비는지.</li>
 *   <li>스탬피드(2026-12-17): 모든 {@code @Cacheable} 이 {@code sync = true} 인지(구조), 빈 키에 요청이 한꺼번에 몰려도
 *       DB 조회가 한 번인지(동작).</li>
 * </ul>
 */
@DisplayName("캐시 무효화 누락 검사 (§2-6)")
class CacheEvictCoverageTest {

    /** application.yml {@code spring.cache.cache-names} 와 같아야 한다. */
    static final Set<String> CACHE_NAMES = Set.of("exercises", "exerciseReferences", "feedbackTemplates");

    /**
     * 캐시된 엔티티(Exercise·ExerciseReference)를 쓰는 서비스. 여기의 public 쓰기 메서드({@code @Transactional},
     * readOnly 아님)는 {@code exercises} 를 비우거나 아래 {@link #NO_EVICT_NEEDED} 에 이유와 함께 있어야 한다.
     * 새 쓰기 서비스를 만들면 여기에 더한다.
     */
    static final List<Class<?>> WRITERS = List.of(
            AdminExerciseService.class, PoseDataService.class, ReferenceExtractionStatusService.class);

    /** 무효화가 필요 없는 쓰기 메서드와 그 이유. «클래스#메서드» → 이유. */
    static final Map<String, String> NO_EVICT_NEEDED = Map.of(
            "AdminExerciseService#createExercise",
            "새 id 를 발급한다 — 그 id 로 캐시된 항목이 있을 수 없다",
            "PoseDataService#savePoseDataBatch",
            "회원 세션의 pose_data 를 쓴다 — 종목(Exercise)·기준 좌표는 건드리지 않는다");

    // ── 구조 ──────────────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("구조 (리플렉션)")
    class Structure {

        @Test
        @DisplayName("모든 @Cacheable·@CacheEvict 의 캐시 이름이 등록돼 있고, 키의 #이름 이 실제 파라미터다")
        void namesAndKeysAreReal() throws Exception {
            List<String> problems = new ArrayList<>();
            int checked = 0;
            for (Class<?> type : scanShadowfitTypes()) {
                for (Method m : type.getDeclaredMethods()) {
                    for (CacheSpec spec : specsOf(m)) {
                        checked++;
                        for (String name : spec.cacheNames()) {
                            if (!CACHE_NAMES.contains(name)) {
                                problems.add(where(m) + " — 등록 안 된 캐시 이름 '" + name + "'");
                            }
                        }
                        Set<String> params = Arrays.stream(m.getParameters()).map(Parameter::getName).collect(Collectors.toSet());
                        for (String ref : keyRefs(spec.key())) {
                            if (!params.contains(ref)) {
                                problems.add(where(m) + " — 키 '" + spec.key() + "' 의 #" + ref + " 가 파라미터에 없다 " + params);
                            }
                        }
                    }
                }
            }
            assertThat(checked).as("캐시 애노테이션을 하나도 못 찾으면 스캔이 고장 난 것").isGreaterThanOrEqualTo(10);
            assertThat(problems).isEmpty();
        }

        /**
         * 캐시 스탬피드 — 키가 비어 있을 때(처음·1시간 만료·관리자 수정으로 비운 직후) 요청이 몰리면 {@code sync} 가 없는
         * {@code @Cacheable} 은 «조회 → 없음 → 각자 메서드 실행 → 각자 넣기» 라 몰린 수만큼 DB 를 친다. {@code sync = true} 면
         * Caffeine 이 키마다 한 번만 불러오고 나머지는 그 결과를 기다린다.
         */
        @Test
        @DisplayName("모든 @Cacheable 은 sync = true 다 — 빈 키에 몰린 요청이 DB 를 한 번만 친다")
        void everyCacheableIsSync() throws Exception {
            List<String> notSync = new ArrayList<>();
            int cacheables = 0;
            for (Class<?> type : scanShadowfitTypes()) {
                for (Method m : type.getDeclaredMethods()) {
                    for (CacheSpec spec : specsOf(m)) {
                        if (spec.evict()) continue;
                        cacheables++;
                        if (!spec.sync()) notSync.add(where(m));
                    }
                }
            }
            assertThat(cacheables).as("@Cacheable 을 하나도 못 찾으면 스캔이 고장 난 것").isGreaterThanOrEqualTo(3);
            assertThat(notSync).as("sync = true 가 없는 @Cacheable — 캐시가 빈 순간 몰린 요청이 각자 DB 를 친다").isEmpty();
        }

        /** 트랜잭션 안에서 캐시된 조회를 바로 부르면 연결 풀이 막히거나 옛 값이 캐시에 남는다({@link ReferenceCacheInTransactionTest}). */
        @Test
        @DisplayName("기준 좌표의 캐시된 조회는 ExerciseReferenceReader 만 부른다")
        void onlyTheReaderCallsTheCachedReferenceQuery() throws Exception {
            try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
                List<String> callers = files.filter(f -> f.toString().endsWith(".java")).filter(f -> {
                    try {
                        return Files.readString(f).contains("eferenceRepository.findByExerciseId(");
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }).map(f -> f.getFileName().toString()).toList();
                assertThat(callers).containsExactly("ExerciseReferenceReader.java");
            }
        }

        @Test
        @DisplayName("파라미터 이름이 컴파일에 남아 있다(-parameters) — 없으면 #exerciseId 같은 키가 전부 null 이다")
        void parameterNamesArePresent() throws Exception {
            Method m = AdminExerciseService.class.getMethod("updateAnalysisSupport", Long.class, boolean.class);
            assertThat(m.getParameters()[0].isNamePresent()).isTrue();
            assertThat(m.getParameters()[0].getName()).isEqualTo("exerciseId");
        }

        @Test
        @DisplayName("캐시된 엔티티를 쓰는 public 메서드는 모두 exercises 를 비우거나, 안 비우는 이유가 적혀 있다")
        void everyWriterEvicts() {
            List<String> missing = new ArrayList<>();
            List<String> stale = new ArrayList<>(NO_EVICT_NEEDED.keySet());
            for (Class<?> type : WRITERS) {
                for (Method m : type.getDeclaredMethods()) {
                    if (!Modifier.isPublic(m.getModifiers()) || !isWriteTransaction(m)) {
                        continue;
                    }
                    String id = type.getSimpleName() + "#" + m.getName();
                    boolean evicts = specsOf(m).stream()
                            .anyMatch(s -> s.evict() && s.cacheNames().contains("exercises"));
                    if (evicts) {
                        assertThat(NO_EVICT_NEEDED).as(id + " 는 비우는데 «안 비워도 됨» 목록에도 있다").doesNotContainKey(id);
                    } else if (!NO_EVICT_NEEDED.containsKey(id)) {
                        missing.add(id);
                    }
                    stale.remove(id);
                }
            }
            assertThat(missing)
                    .as("""
                            종목·기준 좌표를 바꿀 수 있는 쓰기 메서드에 @CacheEvict(cacheNames = "exercises", key = "#exerciseId") 가 없다.
                            빠뜨리면 세션 시작이 최대 1시간 옛 값(분석 지원 여부·임계값)을 쓴다.
                            정말 필요 없으면 CacheEvictCoverageTest.NO_EVICT_NEEDED 에 이유와 함께 적는다""")
                    .isEmpty();
            assertThat(stale).as("NO_EVICT_NEEDED 에 있는데 이제 없는 메서드 — 목록에서 지운다").isEmpty();
        }
    }

    // ── 동작 ──────────────────────────────────────────────────────────────────────

    /**
     * 테스트 트랜잭션을 걸지 않는다 — 서비스가 실제로 커밋하는 모양 그대로 본다. 만든 행은 {@link #cleanUp} 이 지운다.
     */
    @Nested
    @SpringBootTest
    @DisplayName("동작 (캐시를 채우고 쓰기 → 그 항목이 빈다)")
    class Behavior {

        @Autowired CacheManager cacheManager;
        @Autowired ExercisesRepository exercisesRepository;
        @Autowired ExerciseReferenceRepository referenceRepository;
        @Autowired CategoryRepository categoryRepository;
        @Autowired AdminExerciseService admin;
        @Autowired PoseDataService poseDataService;
        @Autowired ReferenceExtractionStatusService extractionStatus;
        @Autowired TransactionTemplate tx;

        final List<Long> exerciseIds = new ArrayList<>();
        final List<Long> categoryIds = new ArrayList<>();

        @AfterEach
        void cleanUp() {
            tx.executeWithoutResult(s -> {
                exerciseIds.forEach(id -> {
                    referenceRepository.deleteByExerciseId(id);
                    exercisesRepository.deleteById(id);
                });
                categoryIds.forEach(categoryRepository::deleteById);
            });
            exerciseIds.forEach(id -> {
                cache("exercises").evict(id);
                cache("exerciseReferences").evict(id);
            });
        }

        Cache cache(String name) {
            return cacheManager.getCache(name);
        }

        /** 기준 좌표 4프레임이 있는 종목 — 분석을 켤 수 있는 상태. */
        Long newExercise() {
            Long id = tx.execute(s -> {
                Category c = categoryRepository.save(Category.builder().name("CACHE_T_" + System.nanoTime()).build());
                categoryIds.add(c.getId());
                Exercise e = exercisesRepository.save(Exercise.builder()
                        .name("캐시시험").code("CACHE_T" + (System.nanoTime() % 100000)).category(c).build());
                referenceRepository.saveAll(IntStream.range(0, 4).mapToObj(i -> ExerciseReference.builder()
                        .exercise(e).timestampSec(i * 0.5).jointCoordinates("[]").build()).toList());
                return e.getId();
            });
            exerciseIds.add(id);
            return id;
        }

        /** 세션 시작 경로와 AI 전송 경로로 읽어 두 캐시를 채운다. */
        void warm(Long id) {
            exercisesRepository.findByIdCached(id);
            referenceRepository.findByExerciseId(id);
            assertThat(cache("exercises").get(id)).as("exercises 캐시가 채워져야 시험이 된다").isNotNull();
            assertThat(cache("exerciseReferences").get(id)).as("exerciseReferences 캐시가 채워져야 시험이 된다").isNotNull();
        }

        void assertEvicted(Long id, String... names) {
            for (String n : names) {
                assertThat(cache(n).get(id)).as(n + " 캐시에 옛 항목이 남았다(id=" + id + ")").isNull();
            }
        }

        /**
         * 비우기가 <b>커밋 뒤에</b> 일어나는가. 캐시 프록시가 트랜잭션 프록시 <b>안쪽</b>이면 «비우기 → (아직 커밋 전) →
         * 다른 요청이 옛 값을 DB 에서 읽어 다시 캐시 → 커밋» 이 되어, 비웠는데도 1시간 옛 값이 남는다.
         *
         * <p>{@code ShadowfitApplication} 의 {@code @EnableCaching(order = LOWEST_PRECEDENCE - 1)} 가 캐시를 바깥에 둔다.
         * 예전엔 둘 다 기본값(LOWEST_PRECEDENCE)이라 등록 순서로 <b>우연히</b> 바깥이었다. 설정을 옮기다 뒤집히면 여기서 잡는다.
         * (바깥 트랜잭션 안에서 이 메서드를 부르면 그 바깥 커밋 전에 비워진다 — 지금 그런 호출부는 없다.)
         */
        @Test
        @DisplayName("캐시 프록시가 트랜잭션 프록시 바깥이다 — 비우기가 커밋 뒤에 일어난다")
        void evictRunsAfterCommit() {
            List<String> chain = Arrays.stream(((org.springframework.aop.framework.Advised) admin).getAdvisors())
                    .map(a -> a.getAdvice().getClass().getSimpleName()).toList();
            assertThat(chain).contains("CacheInterceptor", "TransactionInterceptor");
            assertThat(chain.indexOf("CacheInterceptor"))
                    .as("advisor 순서 %s — CacheInterceptor 가 앞(바깥)이어야 한다", chain)
                    .isLessThan(chain.indexOf("TransactionInterceptor"));
        }

        /**
         * 빈 키에 32개 요청을 한꺼번에 보내면 불러오기는 한 번이어야 한다. Caffeine 통계(application.yml {@code recordStats})의
         * loadCount 로 센다 — sync 가 없으면 Spring 이 «get → 메서드 → put» 으로 처리해 loadCount 가 아예 늘지 않으므로,
         * sync 를 빼면 이 시험이 실패한다.
         */
        @Test
        @DisplayName("스탬피드 — 빈 키에 32개 요청이 몰려도 exercises·exerciseReferences 를 한 번씩만 불러온다")
        void concurrentMissLoadsOnce() throws Exception {
            Long id = newExercise();
            assertThat(cache("exercises").get(id)).isNull();
            assertThat(cache("exerciseReferences").get(id)).isNull();
            long exBefore = loads("exercises");
            long refBefore = loads("exerciseReferences");

            int n = 32;
            CyclicBarrier start = new CyclicBarrier(n);
            ExecutorService pool = Executors.newFixedThreadPool(n);
            try {
                List<Future<Integer>> results = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    results.add(pool.submit(() -> {
                        start.await(10, TimeUnit.SECONDS);
                        exercisesRepository.findByIdCached(id).orElseThrow();
                        return referenceRepository.findByExerciseId(id).size();
                    }));
                }
                for (Future<Integer> r : results) {
                    assertThat(r.get(30, TimeUnit.SECONDS)).isEqualTo(4);
                }
            } finally {
                pool.shutdownNow();
            }
            assertThat(loads("exercises") - exBefore).as("exercises 를 불러온 횟수").isEqualTo(1);
            assertThat(loads("exerciseReferences") - refBefore).as("exerciseReferences 를 불러온 횟수").isEqualTo(1);
        }

        long loads(String name) {
            return ((CaffeineCache) cache(name)).getNativeCache().stats().loadCount();
        }

        @Test
        @DisplayName("updateExercise")
        void updateExercise() {
            Long id = newExercise();
            warm(id);
            admin.updateExercise(id, new ExerciseUpdateDto(null, null, null, "바뀐 설명", null, null, null));
            assertEvicted(id, "exercises");
            assertThat(exercisesRepository.findByIdCached(id).orElseThrow().getDescription()).isEqualTo("바뀐 설명");
        }

        @Test
        @DisplayName("updateThresholds")
        void updateThresholds() {
            Long id = newExercise();
            warm(id);
            admin.updateThresholds(id, new ThresholdUpdateDto(new BigDecimal("85"), new BigDecimal("55")));
            assertEvicted(id, "exercises");
        }

        @Test
        @DisplayName("updateAnalysisSupport — 세션 시작이 이 플래그를 캐시로 읽는다")
        void updateAnalysisSupport() {
            Long id = newExercise();
            warm(id);
            admin.updateAnalysisSupport(id, true);
            assertEvicted(id, "exercises");
            assertThat(exercisesRepository.findByIdCached(id).orElseThrow().getAnalysisSupported()).isTrue();
        }

        @Test
        @DisplayName("attachReferenceVideo")
        void attachReferenceVideo() {
            Long id = newExercise();
            tx.executeWithoutResult(s -> referenceRepository.deleteByExerciseId(id));   // 기준이 있으면 등록이 거부된다
            warm(id);
            Consumer<String> noop = previous -> { };
            admin.attachReferenceVideo(id, "reference/cache-test.mp4", noop);
            assertEvicted(id, "exercises");
        }

        @Test
        @DisplayName("replaceReferencePoses — 기준 좌표와 종목 둘 다")
        void replaceReferencePoses() {
            Long id = newExercise();
            tx.executeWithoutResult(s -> referenceRepository.deleteByExerciseId(id));   // 기준이 있으면 등록이 거부된다
            warm(id);
            var frames = IntStream.range(0, 5)
                    .mapToObj(i -> new AdminReferencePosesDto.Frame(i * 0.4, "[]")).toList();
            admin.replaceReferencePoses(id, new AdminReferencePosesDto("MANNEQUIN_3D", frames));
            assertEvicted(id, "exercises", "exerciseReferences");
            assertThat(referenceRepository.findByExerciseId(id)).hasSize(5);
        }

        @Test
        @DisplayName("deleteReferencePoses — 기준 좌표와 종목 둘 다")
        void deleteReferencePoses() {
            Long id = newExercise();
            warm(id);
            admin.deleteReferencePoses(id);
            assertEvicted(id, "exercises", "exerciseReferences");
            assertThat(referenceRepository.findByExerciseId(id)).isEmpty();
        }

        @Test
        @DisplayName("deleteExercise")
        void deleteExercise() {
            Long id = newExercise();
            warm(id);
            tx.executeWithoutResult(s -> referenceRepository.deleteByExerciseId(id));
            admin.deleteExercise(id);
            assertEvicted(id, "exercises");
            assertThat(exercisesRepository.findByIdCached(id)).isEmpty();
        }

        @Test
        @DisplayName("PoseDataService.saveReferencePoses (AI 역호출)")
        void saveReferencePoses() {
            Long id = newExercise();
            warm(id);
            poseDataService.saveReferencePoses(id, List.of(), "시험 실패 사유");
            assertEvicted(id, "exercises", "exerciseReferences");
        }

        @Test
        @DisplayName("ReferenceExtractionStatusService.markFailed")
        void markFailed() {
            Long id = newExercise();
            warm(id);
            extractionStatus.markFailed(id, "시험");
            assertEvicted(id, "exercises");
        }
    }

    // ── 도우미 ────────────────────────────────────────────────────────────────────

    record CacheSpec(boolean evict, List<String> cacheNames, String key, boolean sync) { }

    static List<CacheSpec> specsOf(Method m) {
        List<CacheSpec> out = new ArrayList<>();
        Cacheable c = m.getAnnotation(Cacheable.class);
        if (c != null) out.add(new CacheSpec(false, names(c.cacheNames(), c.value()), c.key(), c.sync()));
        CacheEvict e = m.getAnnotation(CacheEvict.class);
        if (e != null) out.add(evictSpec(e));
        Caching g = m.getAnnotation(Caching.class);
        if (g != null) {
            for (Cacheable x : g.cacheable()) out.add(new CacheSpec(false, names(x.cacheNames(), x.value()), x.key(), x.sync()));
            for (CacheEvict x : g.evict()) out.add(evictSpec(x));
        }
        return out;
    }

    static CacheSpec evictSpec(CacheEvict e) {
        return new CacheSpec(true, names(e.cacheNames(), e.value()), e.key(), false);
    }

    static List<String> names(String[] a, String[] b) {
        List<String> out = new ArrayList<>(Arrays.asList(a));
        out.addAll(Arrays.asList(b));
        return out;
    }

    static final Pattern KEY_REF = Pattern.compile("#(\\w+)");
    static final Set<String> SPEL_BUILTINS = Set.of("root", "result", "this");

    static List<String> keyRefs(String key) {
        List<String> out = new ArrayList<>();
        Matcher mt = KEY_REF.matcher(key);
        while (mt.find()) {
            String r = mt.group(1);
            if (!SPEL_BUILTINS.contains(r) && !r.matches("[ap]\\d+")) out.add(r);
        }
        return out;
    }

    static boolean isWriteTransaction(Method m) {
        Transactional t = m.getAnnotation(Transactional.class);
        if (t == null) t = m.getDeclaringClass().getAnnotation(Transactional.class);
        return t != null && !t.readOnly();
    }

    static String where(Method m) {
        return m.getDeclaringClass().getSimpleName() + "#" + m.getName();
    }

    /** com.shadowfit 아래 모든 타입(인터페이스 포함 — 리포지토리의 @Cacheable 이 거기 있다). */
    static List<Class<?>> scanShadowfitTypes() throws ClassNotFoundException {
        var scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition beanDefinition) {
                return true;
            }
        };
        scanner.addIncludeFilter((reader, factory) -> true);
        List<Class<?>> out = new ArrayList<>();
        for (var bd : scanner.findCandidateComponents("com.shadowfit")) {
            String name = bd.getBeanClassName();
            if (name == null || name.contains("Test") || name.startsWith("com.shadowfit.grpc")) continue;
            out.add(Class.forName(name, false, CacheEvictCoverageTest.class.getClassLoader()));
        }
        return out;
    }
}
