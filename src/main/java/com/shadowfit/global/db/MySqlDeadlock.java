package com.shadowfit.global.db;

import java.sql.SQLException;

/** 교착으로 되돌려진 트랜잭션인지 가린다. 잠금 대기 시간 초과(1205)도 같은 Spring 예외로 오므로 오류 번호를 본다. */
public final class MySqlDeadlock {

    private static final int ERROR_CODE = 1213;

    private MySqlDeadlock() {
    }

    public static boolean isCauseOf(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getErrorCode() == ERROR_CODE) {
                return true;
            }
        }
        return false;
    }
}
