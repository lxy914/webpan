package com.liuxy.webpan.common;

import java.sql.Timestamp;
import java.time.LocalDateTime;

/**
 * SQLite 中 LocalDateTime 固定以 epoch 毫秒（INTEGER）存储，与旧 Hibernate
 * SQLite 方言写出的数据格式一致，迁移前后数据可以直接互读。
 */
public final class SqlTime {

    private SqlTime() {
    }

    public static Long toMillis(LocalDateTime time) {
        return time == null ? null : Timestamp.valueOf(time).getTime();
    }

    public static LocalDateTime fromMillis(Long millis) {
        return millis == null ? null : new Timestamp(millis).toLocalDateTime();
    }

    /** 读取可空的时间列（INTEGER 毫秒） */
    public static LocalDateTime getNullable(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : new Timestamp(value).toLocalDateTime();
    }
}
