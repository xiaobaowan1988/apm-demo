package com.example.apm.valuelog;

import com.mongodb.client.MongoClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.mongo.MongoClientSettingsBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.util.function.UnaryOperator;

/** 引入本模块即生效，无条件记录每次 MySQL、Redis、MongoDB 调用的输入和输出。 */
@AutoConfiguration
@ConditionalOnProperty(name = "value-log.enabled", matchIfMissing = true)
@EnableConfigurationProperties(ValueLogProperties.class)
public class ValueLogAutoConfiguration {

    private static <T> BeanPostProcessor wrapBeans(Class<T> type, UnaryOperator<T> wrapper) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                return type.isInstance(bean) ? wrapper.apply(type.cast(bean)) : bean;
            }
        };
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({DataSource.class, DelegatingDataSource.class})
    static class Jdbc {
        @Bean
        static BeanPostProcessor jdbcValueLog(ObjectProvider<ValueLogProperties> properties) {
            return wrapBeans(DataSource.class,
                target -> new JdbcValueLog(target, new ValueLogger(properties.getObject())));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RedisConnectionFactory.class)
    static class Redis {
        @Bean
        static BeanPostProcessor redisValueLog(ObjectProvider<ValueLogProperties> properties) {
            return wrapBeans(RedisConnectionFactory.class,
                target -> new RedisValueLog(new ValueLogger(properties.getObject())).wrap(target));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MongoClient.class)
    static class Mongo {
        @Bean
        MongoClientSettingsBuilderCustomizer mongoValueLog(ValueLogProperties properties) {
            return settings -> settings.addCommandListener(new MongoValueLog(new ValueLogger(properties)));
        }
    }
}
