package com.yanwei.platform.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yanwei.platform.identity.ActorFilter;
import com.yanwei.platform.service.ActorService;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * @ClassName ActorConfig
 * @Description 给 /api 挂跳转身份
 */
@Configuration
public class ActorConfig {

    @Bean
    public FilterRegistrationBean<MethodOverrideFilter> methodOverrideFilter() {
        FilterRegistrationBean<MethodOverrideFilter> bean = new FilterRegistrationBean<>();
        bean.setFilter(new MethodOverrideFilter());
        bean.addUrlPatterns("/api/*");
        bean.setOrder(-10);
        return bean;
    }

    @Bean
    public FilterRegistrationBean<ActorFilter> actorFilter(ActorService actors, ObjectMapper mapper) {
        FilterRegistrationBean<ActorFilter> bean = new FilterRegistrationBean<>();
        bean.setFilter(new ActorFilter(actors, mapper));
        bean.addUrlPatterns("/api/*");
        bean.setOrder(0);
        return bean;
    }
}
