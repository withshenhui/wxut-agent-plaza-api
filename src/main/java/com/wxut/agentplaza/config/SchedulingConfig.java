package com.wxut.agentplaza.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 启用定时任务（价格雷达每日快照等） */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}