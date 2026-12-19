package cn.tiantian.rule;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 内部核保记录查询接口，供保险服务在提交投保单时校验核保结论。 */
@RestController
@RequestMapping("/internal/underwriting")
class UnderwritingInternalApi {
    private final UnderwritingService underwriting;

    UnderwritingInternalApi(UnderwritingService underwriting) {
        this.underwriting = underwriting;
    }

    @GetMapping("/{id}")
    UnderwritingRecord get(@PathVariable String id) {
        return underwriting.find(id);
    }
}
