package com.shadowfit;

import io.github.cdimascio.dotenv.Dotenv;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.core.Ordered;
import org.springframework.scheduling.annotation.EnableAsync;

// @EnableScheduling 은 SchedulerConfig 에 있다. 여기에도 있으면 그쪽의 on/off 스위치가
// 무력해진다 — 두 곳 중 하나만 걸려도 스케줄링은 켜지기 때문이다.
@EnableAsync
// 캐시 프록시를 트랜잭션 프록시 «바깥» 에 둔다 — @CacheEvict 가 커밋 «뒤에» 비우도록.
// 안쪽이면 «비우기 → (커밋 전) 다른 요청이 옛 값을 다시 캐시 → 커밋» 으로 비웠는데도 1시간 옛 값이 남는다.
// 기본값은 둘 다 LOWEST_PRECEDENCE 라 등록 순서로 우연히 갈렸다. CacheEvictCoverageTest 가 이 순서를 지킨다.
@EnableCaching(order = Ordered.LOWEST_PRECEDENCE - 1)
@SpringBootApplication
public class ShadowfitApplication {

	public static void main(String[] args) {
		Dotenv.configure()
				.directory("../")
				.ignoreIfMissing()
				.systemProperties()
				.load();
		SpringApplication.run(ShadowfitApplication.class, args);
	}

}
