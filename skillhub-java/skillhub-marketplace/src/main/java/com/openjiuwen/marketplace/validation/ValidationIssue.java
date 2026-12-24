package com.openjiuwen.marketplace.validation;

/** 可定位的校验问题，仅包含规则编号、包内路径、字段和脱敏提示。 */
public record ValidationIssue(String rule, String file, String field, String message) { }
