package cn.tiantian.insurance;

import java.math.BigDecimal;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/** 启动时幂等写入六款虚构产品；已存在的产品保持运营改动不变。 */
@Component
class CatalogSeeder implements InitializingBean {
    private final CatalogRepository repo;

    CatalogSeeder(CatalogRepository repo) {
        this.repo = repo;
    }

    /** 在 Web 端口开始接收请求前完成种子写入，避免启动瞬间读到空目录。 */
    @Override
    public void afterPropertiesSet() {
        for (CatalogSeedData.SeedProduct seed : CatalogSeedData.catalog()) {
            if (repo.findProduct(seed.id()).isPresent()) continue;
            repo.insertProduct(new ProductRecord(seed.id(), seed.name(), seed.kind(),
                    seed.underwritingPack(), true, seed.sortOrder()));
            for (CatalogSeedData.SeedPlan plan : seed.plans()) {
                repo.insertPlan(new PlanRecord(
                        plan.id(), seed.id(), plan.name(), plan.enabled(),
                        new BigDecimal(plan.rate()), plan.waitDays(), new BigDecimal(plan.deductible()),
                        plan.amountMin(), plan.amountMax(), plan.amountStep(),
                        plan.ageMin(), plan.ageMax(), plan.occupationMax(),
                        plan.highRiskOccupation(), plan.highRiskAmountCap(), plan.sortOrder()));
                for (CatalogSeedData.SeedCoverage coverage : plan.coverages()) {
                    repo.insertCoverage(new CoverageRecord(coverage.id(), plan.id(), coverage.name(),
                            coverage.description(), new BigDecimal(coverage.benefitRatio()),
                            coverage.sortOrder()));
                }
                for (CatalogSeedData.SeedPeriod period : plan.periods()) {
                    repo.insertPeriod(plan.id(),
                            new PeriodRecord(period.coveragePeriod(), period.paymentPeriod(), period.sortOrder()));
                }
                for (CatalogSeedData.SeedFactor factor : plan.factors()) {
                    repo.insertFactor(plan.id(), new FactorRecord(factor.dimension(), factor.value(),
                            new BigDecimal(factor.multiplier())));
                }
            }
        }
    }
}
