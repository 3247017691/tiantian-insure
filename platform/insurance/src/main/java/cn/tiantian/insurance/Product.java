package cn.tiantian.insurance;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import org.apache.ibatis.annotations.Mapper;

public class Product {
    @TableId public String id;
    public String name;
    public String kind;
    public BigDecimal rate;
    public Boolean enabled;

    public Product() {}

    public Product(String id, String name, String kind, BigDecimal rate, Boolean enabled) {
        this.id = id;
        this.name = name;
        this.kind = kind;
        this.rate = rate;
        this.enabled = enabled;
    }
}

@Mapper
interface Products extends BaseMapper<Product> {}
