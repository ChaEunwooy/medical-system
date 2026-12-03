package com.smarttriage.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smarttriage.entity.Schedule;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface ScheduleMapper extends BaseMapper<Schedule> {

    /**
     * 条件原子扣减号源（配合 Redis Lua 预扣兜底）。
     */
    @Update("UPDATE schedule SET available_quota = available_quota - 1, version = version + 1 " +
            "WHERE id = #{id} AND available_quota > 0 AND status = 1")
    int decrementQuota(@Param("id") Long id);

    /**
     * 退号/超时关单回滚号源（不超过总号源上限）。
     */
    @Update("UPDATE schedule SET available_quota = LEAST(total_quota, available_quota + 1), version = version + 1 WHERE id = #{id}")
    int incrementQuota(@Param("id") Long id);
}
