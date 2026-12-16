package com.vid2note.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.autoconfigure.ConfigurationCustomizer;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.apache.ibatis.type.JdbcType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis Plus 插件配置：分页拦截器负责在 selectPage 时执行 count 查询，
 * 缺它时 Page.total 恒为 0（records 正常）。
 * 便携版（SQLite）与 MySQL 版共用这份代码：按数据源 URL 选分页方言，
 * SQLite 的 LIMIT ? OFFSET ? 与 MySQL 的 LIMIT ?,? 语法不同。
 */
@Configuration
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor(
            @Value("${spring.datasource.url:}") String datasourceUrl) {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        DbType dbType = datasourceUrl != null && datasourceUrl.startsWith("jdbc:sqlite:")
                ? DbType.SQLITE : DbType.MYSQL;
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(dbType));
        return interceptor;
    }

    /** byte[] 列改用 getBytes/setBytes（sqlite-jdbc 不支持 ResultSet.getBlob） */
    @Bean
    public ConfigurationCustomizer bytesTypeHandlerCustomizer() {
        return configuration -> {
            BytesTypeHandler handler = new BytesTypeHandler();
            configuration.getTypeHandlerRegistry().register(byte[].class, handler);
            configuration.getTypeHandlerRegistry().register(byte[].class, JdbcType.BLOB, handler);
            configuration.getTypeHandlerRegistry().register(byte[].class, JdbcType.VARBINARY, handler);
        };
    }
}
