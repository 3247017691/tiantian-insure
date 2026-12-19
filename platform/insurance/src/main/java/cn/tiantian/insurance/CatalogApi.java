package cn.tiantian.insurance;

import cn.tiantian.common.api.RequestHeaders;
import cn.tiantian.common.domain.EnabledUpdateRequest;
import cn.tiantian.common.domain.FactorUpdateRequest;
import cn.tiantian.common.domain.PlanConfigDto;
import cn.tiantian.common.domain.ProductDetailDto;
import cn.tiantian.common.domain.ProductDetailDto.PlanDetailDto;
import cn.tiantian.common.domain.ProductDto;
import cn.tiantian.common.domain.RateUpdateRequest;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class CatalogApi {
    private final CatalogService catalog;
    private final CatalogAdminService adminService;
    private final AdminGuard adminGuard;

    CatalogApi(CatalogService catalog, CatalogAdminService adminService, AdminGuard adminGuard) {
        this.catalog = catalog;
        this.adminService = adminService;
        this.adminGuard = adminGuard;
    }

    @GetMapping("/products")
    List<ProductDto> products() {
        return catalog.listProducts();
    }

    @GetMapping("/products/{id}")
    ProductDetailDto product(@PathVariable String id) {
        return catalog.productDetail(id);
    }

    /** 旧版运营接口兼容：校验管理令牌后更新产品及默认方案费率。 */
    @PutMapping("/products")
    void legacySave(
            @RequestHeader(value = RequestHeaders.X_ADMIN, required = false) String key,
            @RequestBody ProductDto product) {
        adminGuard.require(key);
        adminService.updateLegacyProduct(product);
    }

    @PostMapping("/admin/plans")
    PlanDetailDto createPlan(
            @RequestHeader(value = RequestHeaders.X_ADMIN, required = false) String key,
            @RequestBody PlanConfigDto command) {
        adminGuard.require(key);
        return adminService.createPlan(command);
    }

    @PutMapping("/admin/plans/{planId}")
    PlanDetailDto upsertPlan(
            @RequestHeader(value = RequestHeaders.X_ADMIN, required = false) String key,
            @PathVariable String planId,
            @RequestBody PlanConfigDto command) {
        adminGuard.require(key);
        return adminService.upsertPlan(planId, command);
    }

    @PutMapping("/admin/plans/{planId}/rate")
    PlanDetailDto updateRate(
            @RequestHeader(value = RequestHeaders.X_ADMIN, required = false) String key,
            @PathVariable String planId,
            @RequestBody RateUpdateRequest request) {
        adminGuard.require(key);
        return adminService.updateRate(planId, request == null ? null : request.rate());
    }

    @RequestMapping(
            value = "/admin/plans/{planId}/factors",
            method = {RequestMethod.PUT, RequestMethod.POST})
    PlanDetailDto upsertFactor(
            @RequestHeader(value = RequestHeaders.X_ADMIN, required = false) String key,
            @PathVariable String planId,
            @RequestBody FactorUpdateRequest request) {
        adminGuard.require(key);
        return adminService.upsertFactor(planId, request);
    }

    @RequestMapping(
            value = "/admin/plans/{planId}/factors/{dimension}/{value}",
            method = {RequestMethod.PUT, RequestMethod.POST})
    PlanDetailDto upsertFactorByPath(
            @RequestHeader(value = RequestHeaders.X_ADMIN, required = false) String key,
            @PathVariable String planId,
            @PathVariable String dimension,
            @PathVariable String value,
            @RequestBody FactorUpdateRequest request) {
        adminGuard.require(key);
        BigDecimal multiplier = request == null ? null : request.multiplier();
        return adminService.upsertFactor(planId, new FactorUpdateRequest(dimension, value, multiplier));
    }

    @PutMapping("/admin/plans/{planId}/enabled")
    PlanDetailDto setEnabled(
            @RequestHeader(value = RequestHeaders.X_ADMIN, required = false) String key,
            @PathVariable String planId,
            @RequestBody EnabledUpdateRequest request) {
        adminGuard.require(key);
        return adminService.setEnabled(planId, request == null ? null : request.enabled());
    }
}
