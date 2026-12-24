package com.openjiuwen.starter;

import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * SkillHub 启动入口。
 */
@SpringBootApplication(scanBasePackages = "com.openjiuwen")
@MapperScan(basePackages = "com.openjiuwen", annotationClass = Mapper.class)
public class SkillHubApplication {

    public static void main(String[] args) {
        SpringApplication.run(SkillHubApplication.class, args);
    }
}
