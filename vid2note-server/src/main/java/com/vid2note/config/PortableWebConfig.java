package com.vid2note.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;

/**
 * 便携版静态资源托管（Docker 版仍由 nginx 托管前端，不启用本配置）：
 * 打包时以 -Pembed-web 把 vid2note-web/dist 打进 jar 的 static/；这里提供
 * 1) 静态文件（/assets/*、favicon 等）
 * 2) SPA history fallback：非 /api、/internal、/actuator 且看起来不是静态文件（末段无点）的路径回 index.html
 * 缺失的 /api/* 或带后缀的静态资源不回退（保持 404）。
 * 对应的 application-portable.yml 设了 spring.web.resources.add-mappings=false，避免默认 /** 映射抢占。
 */
@Configuration
@Profile("portable")
public class PortableWebConfig implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/**")
                .addResourceLocations("classpath:/static/")
                .resourceChain(true)
                .addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String resourcePath, Resource location) throws IOException {
                        if (resourcePath == null || resourcePath.isEmpty()) {
                            return indexHtml();
                        }
                        Resource resource = super.getResource(resourcePath, location);
                        if (resource != null) {
                            return resource;
                        }
                        if (resourcePath.startsWith("api/") || resourcePath.startsWith("internal/")
                                || resourcePath.startsWith("actuator/")) {
                            return null;
                        }
                        String last = resourcePath.substring(resourcePath.lastIndexOf('/') + 1);
                        if (last.contains(".")) {
                            return null;
                        }
                        return indexHtml();
                    }
                });
    }

    private static Resource indexHtml() {
        ClassPathResource index = new ClassPathResource("static/index.html");
        return index.exists() ? index : null;
    }
}
