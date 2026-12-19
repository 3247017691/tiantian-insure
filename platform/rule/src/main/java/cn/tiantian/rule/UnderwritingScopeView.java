package cn.tiantian.rule;

import java.util.List;

/** 产品核保范围对外返回：年龄/职业硬边界、高龄复核阈值与禁忌疾病清单。 */
public record UnderwritingScopeView(
        String productId,
        String productName,
        int ageMin,
        int ageMax,
        int reviewAge,
        int occupationMax,
        List<String> tabooDiseases) {
    public UnderwritingScopeView {
        tabooDiseases = tabooDiseases == null ? List.of() : List.copyOf(tabooDiseases);
    }
}
