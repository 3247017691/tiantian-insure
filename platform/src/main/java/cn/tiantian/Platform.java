package cn.tiantian;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class Platform {
    public static void main(String[] args) {
        SpringApplication.run(Platform.class, args);
    }
}
