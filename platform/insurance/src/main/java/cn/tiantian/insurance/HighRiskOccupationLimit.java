package cn.tiantian.insurance;

import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;

/** 高危职业等级与保额上限的成对配置校验与试算约束。 */
record HighRiskOccupationLimit(Integer occupation, Integer amountCap) {
    static HighRiskOccupationLimit validate(
            Integer occupation, Integer amountCap, int occupationMax, int amountMax) {
        if ((occupation == null) != (amountCap == null)) {
            throw bad("高危职业等级与保额上限需同时配置");
        }
        if (occupation != null) {
            if (occupation < 1 || occupation > 4 || occupation > occupationMax) {
                throw bad("高危职业等级需为 1 至 4 且不超过职业等级上限");
            }
            if (amountCap <= 0 || amountCap > amountMax) {
                throw bad("高危职业保额上限必须大于 0 且不超过方案保额上限");
            }
        }
        return new HighRiskOccupationLimit(occupation, amountCap);
    }

    boolean exceeds(int occupationClass, int amount) {
        return occupation != null && amountCap != null
                && occupationClass >= occupation && amount > amountCap;
    }

    String violationMessage() {
        return "高危职业（职业等级 " + occupation + " 级及以上）保额上限为 " + amountCap + " 元";
    }

    private static ApiException bad(String message) {
        return new ApiException(ErrorCode.BAD_REQUEST, message);
    }
}
