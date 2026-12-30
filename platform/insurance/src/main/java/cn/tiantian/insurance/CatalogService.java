package cn.tiantian.insurance;

import cn.tiantian.common.domain.ProductDetailDto;
import cn.tiantian.common.domain.ProductDetailDto.CoverageDto;
import cn.tiantian.common.domain.ProductDetailDto.FactorDto;
import cn.tiantian.common.domain.ProductDetailDto.PeriodOptionDto;
import cn.tiantian.common.domain.ProductDetailDto.PlanDetailDto;
import cn.tiantian.common.domain.ProductDto;
import cn.tiantian.common.domain.ProductKind;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
class CatalogService {
    private final CatalogRepository repo;
    private final CatalogCache cache;
    private final ObjectMapper json;

    CatalogService(CatalogRepository repo, CatalogCache cache, ObjectMapper json) {
        this.repo = repo;
        this.cache = cache;
        this.json = json;
    }

    List<ProductDto> listProducts() {
        String cached = cache.get(CatalogCacheKeys.LIST);
        if (cached != null) {
            try {
                return json.readValue(cached, new TypeReference<List<ProductDto>>() {});
            } catch (Exception unreadable) {
                cache.evictList();
            }
        }
        List<ProductDto> result = repo.listProducts(true).stream().map(product -> {
            List<PlanRecord> plans = repo.listPlans(product.id(), true);
            BigDecimal rate = plans.isEmpty() ? null : plans.get(0).rate();
            return new ProductDto(product.id(), product.name(), product.kind(),
                    ProductKind.categoryOf(product.kind()), rate, product.enabled(), plans.size());
        }).toList();
        try {
            cache.put(CatalogCacheKeys.LIST, json.writeValueAsString(result));
        } catch (Exception ignored) {
            // 缓存不可用时仍返回数据库结果。
        }
        return result;
    }

    ProductDetailDto productDetail(String id) {
        String key = CatalogCacheKeys.product(id);
        String cached = cache.get(key);
        if (cached != null) {
            try {
                return json.readValue(cached, ProductDetailDto.class);
            } catch (Exception unreadable) {
                cache.evictProduct(id);
            }
        }
        ProductRecord product = repo.findProduct(id)
                .filter(ProductRecord::enabled)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "产品不存在或已下架"));
        ProductDetailDto detail = detail(product, true);
        try {
            cache.put(key, json.writeValueAsString(detail));
        } catch (Exception ignored) {
            // 缓存不可用时仍返回数据库结果。
        }
        return detail;
    }

    ProductDetailDto detail(ProductRecord product, boolean enabledPlansOnly) {
        List<PlanDetailDto> plans = repo.listPlans(product.id(), enabledPlansOnly).stream()
                .map(this::planDetail)
                .toList();
        return new ProductDetailDto(product.id(), product.name(), product.kind(),
                ProductKind.categoryOf(product.kind()), product.underwritingPack(), product.enabled(), plans);
    }

    PlanDetailDto planDetail(PlanRecord plan) {
        List<PeriodOptionDto> periods = repo.listPeriods(plan.id()).stream()
                .map(p -> new PeriodOptionDto(p.coveragePeriod(), p.paymentPeriod()))
                .toList();
        List<CoverageDto> coverages = repo.listCoverages(plan.id()).stream()
                .map(c -> new CoverageDto(c.id(), c.name(), c.description(), c.benefitRatio()))
                .toList();
        List<FactorDto> factors = repo.listFactors(plan.id()).stream()
                .map(f -> new FactorDto(f.dimension(), f.value(),
                        FactorDimensions.labelOf(f.dimension(), f.value()), f.multiplier()))
                .toList();
        return new PlanDetailDto(plan.id(), plan.productId(), plan.name(), plan.enabled(),
                plan.rate(), plan.waitDays(), plan.deductible(), plan.amountMin(), plan.amountMax(),
                plan.amountStep(), plan.ageMin(), plan.ageMax(), plan.occupationMax(),
                plan.highRiskOccupation(), plan.highRiskAmountCap(), periods, coverages, factors);
    }
}
