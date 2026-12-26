package com.wxut.agentplaza.dto;

import lombok.Data;

@Data
public class ModelQueryDTO {
    private String category;
    private String keyword;
    /** 管理端筛选：供应商 */
    private String provider;
    /** 管理端筛选：模型类型 */
    private String type;
    private Integer page = 1;
    private Integer size = 20;
}
