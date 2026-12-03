package com.smarttriage.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class QueueProgressVO {
    private Long scheduleId;
    private Integer currentCallingNo;
    private Integer myQueueNo;
    private Integer waitingAhead;
    private Boolean checkedIn;
    private Boolean missed;
}
