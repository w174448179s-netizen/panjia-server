package com.panjia.ledger.dto;

import lombok.Data;

/**
 * 用户名回填（避免 Map 取值在 PostgreSQL 下因别名大小写折叠返回 null 导致空指针）。
 */
@Data
public class UserNameDTO {

    private Long userId;

    private String nickName;
}
