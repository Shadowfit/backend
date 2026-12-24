package com.shadowfit.service.report;

import com.shadowfit.dto.report.record.DailyLogRequestDto;
import com.shadowfit.global.error.BusinessException;
import com.shadowfit.global.error.ErrorCode;
import com.shadowfit.repository.member.MemberRepository;
import com.shadowfit.repository.report.DailyLogRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("DailyLogService — 날짜 범위")
class DailyLogServiceTest {

    private final DailyLogRepository dailyLogRepository = mock(DailyLogRepository.class);
    private final MemberRepository memberRepository = mock(MemberRepository.class);
    private final DailyLogService service = new DailyLogService(dailyLogRepository, memberRepository);

    @ParameterizedTest
    @ValueSource(strings = {"+70706-05-04", "+10000-01-01", "0999-12-31"})
    @DisplayName("MySQL 이 못 담는 날짜는 저장하지 않고 INVALID_INPUT_VALUE")
    void rejectsDateMysqlCannotStore(String date) {
        when(memberRepository.existsById(1L)).thenReturn(true);

        assertThatThrownBy(() -> service.saveOrUpdateLog(1L, request(date)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_INPUT_VALUE);
        verifyNoInteractions(dailyLogRepository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1000-01-01", "2026-12-25", "9999-12-31"})
    @DisplayName("담을 수 있는 날짜는 저장한다")
    void savesStorableDate(String date) {
        when(memberRepository.existsById(1L)).thenReturn(true);

        service.saveOrUpdateLog(1L, request(date));

        verify(dailyLogRepository).upsertMemoAndMood(1L, LocalDate.parse(date), "메모", null);
    }

    private static DailyLogRequestDto request(String date) {
        return new DailyLogRequestDto(LocalDate.parse(date), "메모", null);
    }
}
