package com.yanwei.platform;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * @ClassName PlatformApplication
 * @Description 延伟电力数字化平台入口
 */
@SpringBootApplication(scanBasePackages = "com.yanwei")
@MapperScan({"com.yanwei.platform.mapper", "com.yanwei.archive.mapper", "com.yanwei.order.mapper", "com.yanwei.qc.mapper", "com.yanwei.ship.mapper"})
public class PlatformApplication {

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        SpringApplication.run(PlatformApplication.class, args);
    }
}
