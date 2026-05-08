package com.guardrail.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.util.List;

@Configuration
public class RedisConfig {

    /**
     * Use String serializers throughout — keeps keys human-readable in redis-cli.
     */
    @Bean
    public RedisTemplate<String, String> redisTemplate(RedisConnectionFactory factory) {
        RedisTemplate<String, String> template = new RedisTemplate<>();
        template.setConnectionFactory(factory);
        template.setKeySerializer(new StringRedisSerializer());
        template.setValueSerializer(new StringRedisSerializer());
        template.setHashKeySerializer(new StringRedisSerializer());
        template.setHashValueSerializer(new StringRedisSerializer());
        template.afterPropertiesSet();
        return template;
    }

    /**
     * Lua script: atomically INCR a counter and roll back if it exceeds a cap.
     *
     * KEYS[1] = the counter key (e.g. post:42:bot_count)
     * ARGV[1] = the cap (e.g. 100)
     *
     * Returns a two-element list:
     *   [1, newCount]  → approved, newCount is the value after increment
     *   [0, oldCount]  → rejected, oldCount is the value before roll-back
     */
    @Bean
    public DefaultRedisScript<List> horizontalCapScript() {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setScriptText(
            "local count = redis.call('INCR', KEYS[1]) " +
            "if count > tonumber(ARGV[1]) then " +
            "  redis.call('DECR', KEYS[1]) " +
            "  return {0, count - 1} " +
            "end " +
            "return {1, count}"
        );
        script.setResultType(List.class);
        return script;
    }
}
