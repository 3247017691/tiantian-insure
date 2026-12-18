package cn.tiantian;

import java.math.BigDecimal;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

public class Product {
    @TableId public String id;
    public String name;
    public String kind;
    public BigDecimal rate;
    public Boolean enabled;
}

@Mapper
interface Products extends BaseMapper<Product> {}
