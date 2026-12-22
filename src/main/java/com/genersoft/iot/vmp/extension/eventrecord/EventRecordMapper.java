package com.genersoft.iot.vmp.extension.eventrecord;

import org.apache.ibatis.annotations.*;
import org.springframework.stereotype.Repository;

import java.util.List;

@Mapper
@Repository
public interface EventRecordMapper {
    @Insert("""
        INSERT INTO wvp_event_record
        (record_id, owner_id, event_id, event_type, channel_id, event_ms, pre_seconds, post_seconds,
         node_id, file_path, created_ms, check_ms, status)
        VALUES (#{recordId}, #{ownerId}, #{eventId}, #{eventType}, #{channelId}, #{eventMs}, #{preSeconds},
                #{postSeconds}, #{nodeId}, #{filePath}, #{createdMs}, #{checkMs}, #{status})
        """)
    int insert(EventRecord record);

    @Select("SELECT * FROM wvp_event_record WHERE owner_id=#{owner} AND channel_id=#{channel} AND event_id=#{event}")
    EventRecord byEvent(@Param("owner") int owner, @Param("channel") int channel, @Param("event") String event);

    @Select("SELECT * FROM wvp_event_record WHERE owner_id=#{owner} AND record_id=#{id}")
    EventRecord get(@Param("owner") int owner, @Param("id") String id);

    @Select("""
        <script>
        SELECT * FROM wvp_event_record WHERE owner_id=#{owner}
        <if test='channel != null'> AND channel_id=#{channel} </if>
        <if test='event != null'> AND event_id=#{event} </if>
        ORDER BY created_ms DESC, record_id LIMIT #{count} OFFSET #{offset}
        </script>
        """)
    List<EventRecord> list(@Param("owner") int owner, @Param("channel") Integer channel,
                           @Param("event") String event, @Param("count") int count, @Param("offset") long offset);

    @Select("""
        SELECT * FROM wvp_event_record WHERE status IN ('SUBMITTING','RECORDING','VERIFYING')
        AND check_ms <= #{now} ORDER BY check_ms LIMIT 16
        """)
    List<EventRecord> due(@Param("now") long now);

    /**
     * 同时比较状态和上次检查时间，避免迟到的提交响应或其他实例覆盖核验结果。
     * @return 更新行数，0 表示任务已被其他线程或实例推进
     */
    @Update("""
        UPDATE wvp_event_record SET status=#{status},reason=#{reason},duration_ms=#{duration},
          file_bytes=#{bytes},check_ms=#{next}
        WHERE record_id=#{row.recordId} AND status=#{row.status} AND check_ms=#{row.checkMs}
        """)
    int move(@Param("row") EventRecord row, @Param("status") EventRecord.State status,
             @Param("reason") String reason, @Param("duration") Long duration,
             @Param("bytes") Long bytes, @Param("next") long next);
}
