package cn.tiantian.insurance;

import cn.tiantian.common.domain.FactorUpdateRequest;
import cn.tiantian.common.domain.PlanConfigDto;
import cn.tiantian.common.domain.ProductDetailDto.CoverageDto;
import cn.tiantian.common.domain.ProductDetailDto.PeriodOptionDto;
import cn.tiantian.common.domain.ProductDetailDto.PlanDetailDto;
import cn.tiantian.common.domain.ProductDto;
import cn.tiantian.common.domain.ProductKind;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 运营配置写操作；事务提交后由缓存层的联动淘汰保证下一次读取立即生效。 */
@Service
class CatalogAdminService {
    private static final BigDecimal ONE = BigDecimal.ONE;

    private final CatalogRepository repo;
    private final CatalogService catalog;
    private final CatalogCache cache;
    private final TransactionTemplate tx;

    CatalogAdminService(
            CatalogRepository repo,
            CatalogService catalog,
            CatalogCache cache,
            PlatformTransactionManager txManager) {
        this.repo = repo;
        this.catalog = catalog;
        this.cache = cache;
        this.tx = new TransactionTemplate(txManager);
    }

    private record ResolvedPlan(PlanRecord plan, List<CoverageRecord> coverages, List<PeriodRecord> periods) {}

    PlanDetailDto createPlan(PlanConfigDto command) {
        if (command == null) throw bad("方案配置不能为空");
        String id = command.id();
        validatePlanId(id);
        if (repo.findPlan(id).isPresent()) throw bad("保障方案已存在: " + id);
        ResolvedPlan resolved = validateAndResolve(id, command, null);
        tx.executeWithoutResult(status -> {
            repo.insertPlan(resolved.plan());
            insertCoverages(resolved.coverages());
            insertPeriods(id, resolved.periods());
        });
        evictAfterCommit(resolved.plan().productId());
        return catalog.planDetail(repo.findPlan(id).orElseThrow());
    }

    PlanDetailDto upsertPlan(String pathId, PlanConfigDto command) {
        validatePlanId(pathId);
        if (command == null) throw bad("方案配置不能为空");
        if (command.id() != null && !command.id().equals(pathId)) {
            throw bad("方案标识与路径不一致");
        }
        PlanRecord existing = repo.findPlan(pathId).orElse(null);
        PlanConfigDto effective = withId(command, pathId);
        ResolvedPlan resolved = validateAndResolve(pathId, effective, existing);
        boolean replaceCoverages = command.coverages() != null;
        boolean replacePeriods = command.periodOptions() != null;
        tx.executeWithoutResult(status -> {
            if (existing == null) {
                repo.insertPlan(resolved.plan());
            } else {
                repo.updatePlan(resolved.plan());
                if (replaceCoverages) repo.deleteCoverages(pathId);
                if (replacePeriods) repo.deletePeriods(pathId);
            }
            if (existing == null || replaceCoverages) insertCoverages(resolved.coverages());
            if (existing == null || replacePeriods) insertPeriods(pathId, resolved.periods());
        });
        evictAfterCommit(resolved.plan().productId());
        return catalog.planDetail(repo.findPlan(pathId).orElseThrow());
    }

    PlanDetailDto updateRate(String planId, BigDecimal rate) {
        PlanRecord plan = requirePlan(planId);
        validateRate(rate);
        tx.executeWithoutResult(status -> repo.updatePlanRate(plan.id(), scaleRate(rate)));
        evictAfterCommit(plan.productId());
        return catalog.planDetail(repo.findPlan(plan.id()).orElseThrow());
    }

    PlanDetailDto upsertFactor(String planId, FactorUpdateRequest request) {
        if (request == null) throw bad("试算因子配置不能为空");
        PlanRecord plan = requirePlan(planId);
        String dimension = request.dimension();
        String value = request.value() == null ? null : request.value().trim();
        FactorDimensions.requireValid(dimension, value);
        BigDecimal multiplier = request.multiplier();
        if (multiplier == null || multiplier.signum() <= 0 || multiplier.scale() > 6
                || multiplier.compareTo(new BigDecimal("100")) > 0) {
            throw bad("试算因子乘数必须大于 0，最多 6 位小数");
        }
        tx.executeWithoutResult(status -> repo.upsertFactor(
                plan.id(), new FactorRecord(dimension, value, multiplier.setScale(6, java.math.RoundingMode.HALF_UP))));
        evictAfterCommit(plan.productId());
        return catalog.planDetail(repo.findPlan(plan.id()).orElseThrow());
    }

    PlanDetailDto setEnabled(String planId, Boolean enabled) {
        PlanRecord plan = requirePlan(planId);
        if (enabled == null) throw bad("启用状态不能为空");
        tx.executeWithoutResult(status -> repo.updatePlanEnabled(plan.id(), enabled));
        evictAfterCommit(plan.productId());
        return catalog.planDetail(repo.findPlan(plan.id()).orElseThrow());
    }

    void updateLegacyProduct(ProductDto command) {
        if (command == null) throw bad("产品配置不能为空");
        String id = command.id();
        if (id == null || !id.matches("[a-z][a-z0-9-]{1,39}")) {
            throw bad("产品标识不合法: " + id);
        }
        if (command.name() == null || command.name().isBlank() || command.name().length() > 64) {
            throw bad("产品名称不能为空且不超过 64 个字符");
        }
        ProductKind kind = ProductKind.parse(command.kind())
                .orElseThrow(() -> bad("险种分类不支持: " + command.kind()));
        if (command.enabled() == null) throw bad("启用状态不能为空");
        if (command.rate() == null || command.rate().signum() <= 0 || command.rate().scale() > 6
                || command.rate().compareTo(new BigDecimal("0.1")) > 0) {
            throw bad("费率必须大于 0 且不超过 0.1，最多 6 位小数");
        }
        BigDecimal rate = scaleRate(command.rate());
        ProductRecord existing = repo.findProduct(id).orElse(null);
        tx.executeWithoutResult(status -> {
            if (existing == null) {
                ProductRecord product = new ProductRecord(id, command.name().trim(), kind.name(), id,
                        command.enabled(), repo.nextProductSortOrder());
                repo.insertProduct(product);
                insertDefaultPlan(id, kind, rate);
            } else {
                ProductRecord product = new ProductRecord(id, command.name().trim(), kind.name(),
                        existing.underwritingPack(), command.enabled(), existing.sortOrder());
                repo.updateProduct(product);
                List<PlanRecord> plans = repo.listPlans(id, false);
                if (plans.isEmpty()) {
                    insertDefaultPlan(id, kind, rate);
                } else {
                    repo.updatePlanRate(plans.get(0).id(), rate);
                }
            }
        });
        evictAfterCommit(id);
    }

    /** 数据库事务提交后才显式淘汰对应产品聚合缓存与列表缓存，避免脏缓存遮蔽新配置。 */
    private void evictAfterCommit(String productId) {
        cache.evictProduct(productId);
        cache.evictList();
    }

    private ResolvedPlan validateAndResolve(String id, PlanConfigDto cmd, PlanRecord existing) {
        String productId = cmd.productId() != null
                ? cmd.productId()
                : existing == null ? null : existing.productId();
        if (productId == null || productId.isBlank()) throw bad("所属产品不能为空");
        if (existing != null && !productId.equals(existing.productId())) {
            throw bad("不能修改方案所属产品");
        }
        if (repo.findProduct(productId).isEmpty()) throw bad("所属产品不存在: " + productId);

        String name = cmd.name() != null ? cmd.name().trim() : existing == null ? null : existing.name();
        if (name == null || name.isBlank() || name.length() > 64) {
            throw bad("方案名称不能为空且不超过 64 个字符");
        }

        BigDecimal rate = cmd.rate() != null ? cmd.rate() : existing == null ? null : existing.rate();
        validateRate(rate);
        rate = scaleRate(rate);

        Integer waitDays = cmd.waitDays() != null
                ? cmd.waitDays() : existing == null ? null : existing.waitDays();
        if (waitDays == null || waitDays < 0) throw bad("等待期不能为负数");
        BigDecimal deductible = cmd.deductible() != null
                ? cmd.deductible() : existing == null ? null : existing.deductible();
        if (deductible == null || deductible.signum() < 0 || deductible.scale() > 2) {
            throw bad("免赔额不能为负数且最多 2 位小数");
        }

        Integer amountMin = cmd.amountMin() != null
                ? cmd.amountMin() : existing == null ? null : existing.amountMin();
        Integer amountMax = cmd.amountMax() != null
                ? cmd.amountMax() : existing == null ? null : existing.amountMax();
        Integer amountStep = cmd.amountStep() != null
                ? cmd.amountStep() : existing == null ? null : existing.amountStep();
        if (amountMin == null || amountMin <= 0) throw bad("投保金额下限必须大于 0");
        if (amountMax == null || amountMax < amountMin) throw bad("投保金额上限不能小于下限");
        if (amountStep == null || amountStep <= 0) throw bad("投保金额步长必须大于 0");
        if (amountMin % amountStep != 0) throw bad("投保金额下限需为步长的整数倍");

        Integer ageMin = cmd.ageMin() != null ? cmd.ageMin() : existing == null ? null : existing.ageMin();
        Integer ageMax = cmd.ageMax() != null ? cmd.ageMax() : existing == null ? null : existing.ageMax();
        if (ageMin == null || ageMin < 0) throw bad("投保年龄下限不能为负数");
        if (ageMax == null || ageMax < ageMin || ageMax > 120) throw bad("投保年龄上限不合法");

        Integer occupationMax = cmd.occupationMax() != null
                ? cmd.occupationMax() : existing == null ? null : existing.occupationMax();
        if (occupationMax == null || occupationMax < 1 || occupationMax > 4) {
            throw bad("职业等级上限需为 1 至 4");
        }

        Integer highRiskOccupation = cmd.highRiskOccupation() != null
                ? cmd.highRiskOccupation() : existing == null ? null : existing.highRiskOccupation();
        Integer highRiskAmountCap = cmd.highRiskAmountCap() != null
                ? cmd.highRiskAmountCap() : existing == null ? null : existing.highRiskAmountCap();
        if ((highRiskOccupation == null) != (highRiskAmountCap == null)) {
            throw bad("高危职业等级与保额上限需同时配置");
        }
        if (highRiskOccupation != null) {
            if (highRiskOccupation < 1 || highRiskOccupation > 4
                    || highRiskOccupation > occupationMax) {
                throw bad("高危职业等级需为 1 至 4 且不超过职业等级上限");
            }
            if (highRiskAmountCap <= 0 || highRiskAmountCap > amountMax) {
                throw bad("高危职业保额上限必须大于 0 且不超过方案保额上限");
            }
        }

        Boolean enabled = cmd.enabled() != null
                ? cmd.enabled() : existing == null ? Boolean.TRUE : existing.enabled();
        List<PeriodRecord> periods = resolvePeriods(id, cmd, existing);
        List<CoverageRecord> coverages = resolveCoverages(id, cmd, existing);
        int sortOrder = existing != null ? existing.sortOrder() : repo.nextPlanSortOrder(productId);

        PlanRecord plan = new PlanRecord(id, productId, name, enabled, rate, waitDays,
                deductible.setScale(2, java.math.RoundingMode.HALF_UP),
                amountMin, amountMax, amountStep, ageMin, ageMax, occupationMax,
                highRiskOccupation, highRiskAmountCap, sortOrder);
        return new ResolvedPlan(plan, coverages, periods);
    }

    private List<PeriodRecord> resolvePeriods(String planId, PlanConfigDto cmd, PlanRecord existing) {
        List<PeriodOptionDto> options = cmd.periodOptions();
        if (options == null) {
            if (existing == null) throw bad("保障期间与缴费期间组合不能为空");
            return repo.listPeriods(planId);
        }
        if (options.isEmpty()) throw bad("保障期间与缴费期间组合不能为空");
        List<PeriodRecord> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int order = 1;
        for (PeriodOptionDto option : options) {
            if (option == null || option.coveragePeriod() <= 0 || option.paymentPeriod() <= 0) {
                throw bad("保障期间与缴费期间必须为正整数年");
            }
            if (option.coveragePeriod() > 60 || option.paymentPeriod() > 60) {
                throw bad("保障期间与缴费期间不能超过 60 年");
            }
            if (option.paymentPeriod() > option.coveragePeriod()) {
                throw bad("缴费期间不能超过保障期间");
            }
            String key = option.coveragePeriod() + ":" + option.paymentPeriod();
            if (!seen.add(key)) throw bad("保障期间与缴费期间组合重复");
            result.add(new PeriodRecord(option.coveragePeriod(), option.paymentPeriod(), order++));
        }
        return result;
    }

    private List<CoverageRecord> resolveCoverages(String planId, PlanConfigDto cmd, PlanRecord existing) {
        List<CoverageDto> inputs = cmd.coverages();
        if (inputs == null) {
            if (existing == null) throw bad("保障责任不能为空");
            return repo.listCoverages(planId);
        }
        if (inputs.isEmpty()) throw bad("保障责任不能为空");
        List<CoverageRecord> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int order = 1;
        for (CoverageDto input : inputs) {
            if (input == null) throw bad("保障责任不能为空");
            String coverageId = input.id();
            if (coverageId == null || !coverageId.matches("[a-z][a-z0-9-]{1,63}")) {
                throw bad("保障责任标识不合法: " + coverageId);
            }
            if (!seen.add(coverageId)) throw bad("保障责任标识重复: " + coverageId);
            if (input.name() == null || input.name().isBlank() || input.name().length() > 64) {
                throw bad("保障责任名称不能为空且不超过 64 个字符");
            }
            if (input.description() == null || input.description().isBlank()
                    || input.description().length() > 255) {
                throw bad("保障责任描述不能为空且不超过 255 个字符");
            }
            BigDecimal ratio = input.benefitRatio();
            if (ratio == null || ratio.signum() <= 0 || ratio.compareTo(ONE) > 0 || ratio.scale() > 4) {
                throw bad("保障责任给付比例需大于 0 且不超过 1，最多 4 位小数");
            }
            result.add(new CoverageRecord(coverageId, planId, input.name().trim(),
                    input.description().trim(), ratio, order++));
        }
        return result;
    }

    private void insertDefaultPlan(String productId, ProductKind kind, BigDecimal rate) {
        boolean savings = "SAVINGS".equals(kind.category());
        int coveragePeriod = savings ? 5 : 1;
        int paymentPeriod = savings ? 5 : 1;
        String planId = productId + "-default";
        PlanRecord plan = new PlanRecord(planId, productId, "默认方案", true, rate, 0,
                new BigDecimal("0.00"), 1000, savings ? 100000 : 1000000, 1000,
                18, 60, 4, null, null, repo.nextPlanSortOrder(productId));
        repo.insertPlan(plan);
        repo.insertCoverage(new CoverageRecord(productId + "-default-benefit", planId,
                "基础保障", "默认保障责任", new BigDecimal("1.0000"), 1));
        repo.insertPeriod(planId, new PeriodRecord(coveragePeriod, paymentPeriod, 1));
        List<FactorRecord> factors = new ArrayList<>(List.of(
                new FactorRecord("AGE_BAND", "18-60", new BigDecimal("1.000000")),
                new FactorRecord("GENDER", "MALE", new BigDecimal("1.000000")),
                new FactorRecord("GENDER", "FEMALE", new BigDecimal("1.000000")),
                new FactorRecord("OCCUPATION_CLASS", "1", new BigDecimal("1.000000")),
                new FactorRecord("OCCUPATION_CLASS", "2", new BigDecimal("1.000000")),
                new FactorRecord("OCCUPATION_CLASS", "3", new BigDecimal("1.000000")),
                new FactorRecord("OCCUPATION_CLASS", "4", new BigDecimal("1.000000")),
                new FactorRecord("SOCIAL_INSURANCE", "YES", new BigDecimal("1.000000")),
                new FactorRecord("SOCIAL_INSURANCE", "NO", new BigDecimal("1.000000")),
                new FactorRecord("COVERAGE_PERIOD", String.valueOf(coveragePeriod), new BigDecimal("1.000000")),
                new FactorRecord("PAYMENT_PERIOD", String.valueOf(paymentPeriod), new BigDecimal("1.000000"))));
        for (FactorRecord factor : factors) repo.insertFactor(planId, factor);
    }

    private void insertCoverages(List<CoverageRecord> coverages) {
        for (CoverageRecord coverage : coverages) repo.insertCoverage(coverage);
    }

    private void insertPeriods(String planId, List<PeriodRecord> periods) {
        for (PeriodRecord period : periods) repo.insertPeriod(planId, period);
    }

    private PlanRecord requirePlan(String planId) {
        if (planId == null || planId.isBlank()) throw bad("方案标识不能为空");
        return repo.findPlan(planId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "保障方案不存在: " + planId));
    }

    private static void validatePlanId(String id) {
        if (id == null || !id.matches("[a-z][a-z0-9-]{1,63}")) {
            throw bad("方案标识不合法: " + id);
        }
    }

    private static void validateRate(BigDecimal rate) {
        if (rate == null) throw bad("费率不能为空");
        if (rate.signum() <= 0 || rate.scale() > 6 || rate.compareTo(ONE) > 0) {
            throw bad("费率必须大于 0 且不超过 1，最多 6 位小数");
        }
    }

    private static BigDecimal scaleRate(BigDecimal rate) {
        return rate.setScale(6, java.math.RoundingMode.HALF_UP);
    }

    private static PlanConfigDto withId(PlanConfigDto cmd, String id) {
        return new PlanConfigDto(id, cmd.productId(), cmd.name(), cmd.enabled(), cmd.rate(),
                cmd.waitDays(), cmd.deductible(), cmd.amountMin(), cmd.amountMax(), cmd.amountStep(),
                cmd.ageMin(), cmd.ageMax(), cmd.occupationMax(), cmd.highRiskOccupation(),
                cmd.highRiskAmountCap(), cmd.periodOptions(), cmd.coverages());
    }

    private static ApiException bad(String message) {
        return new ApiException(ErrorCode.BAD_REQUEST, message);
    }
}
