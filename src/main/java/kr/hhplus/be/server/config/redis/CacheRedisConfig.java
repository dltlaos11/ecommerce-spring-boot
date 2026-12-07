package kr.hhplus.be.server.config.redis;

import java.time.Duration;
import java.util.Map;

import org.apache.commons.pool2.impl.GenericObjectPoolConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisClusterConfiguration;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettucePoolingClientConfiguration;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.lettuce.core.cluster.ClusterClientOptions;
import io.lettuce.core.cluster.ClusterTopologyRefreshOptions;
import io.lettuce.core.internal.HostAndPort;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.DefaultClientResources;
import io.lettuce.core.resource.DnsResolvers;
import io.lettuce.core.resource.MappingSocketAddressResolver;

/**
 * 캐시용 Redis 설정
 * - 단순한 GET/SET 연산에 최적화
 * - Spring Boot와 완벽한 통합
 * - 가벼운 오버헤드
 */
@Configuration
@EnableCaching
public class CacheRedisConfig {

    private final ObjectMapper objectMapper;

    /**
     * Redisson(분산락)과 동일한 접속 정보를 사용한다.
     *
     * 과거 @Value("${spring.data.redis.cluster.nodes:}")로 리스트를 주입받았으나,
     * @Value는 YAML 시퀀스를 List로 바인딩하지 못해 항상 빈 리스트가 되었고
     * 그 결과 캐시/쿠폰용 커넥션만 standalone localhost:6379로 빠지는 문제가 있었다.
     * (@ConfigurationProperties인 RedisProperties는 정상 바인딩된다)
     */
    private final RedisProperties redisProperties;

    public CacheRedisConfig(ObjectMapper objectMapper, RedisProperties redisProperties) {
        this.objectMapper = objectMapper;
        this.redisProperties = redisProperties;
    }

    @Value("${spring.cache.redis.time-to-live:1800000}")
    private long defaultTtl;

    /**
     * Lettuce 공용 리소스. 클러스터 주소 변환표(app.redis.nat-map)가 있으면 주소 변환을 등록한다.
     *
     * 클러스터는 노드가 알려준 주소로 재접속하는데, 로컬에서는 그 주소(172.18.x)가 도커 내부라 닿지 않는다.
     * 과거에는 Redisson(분산락)에만 변환표가 있고 Lettuce에는 없어서, 클러스터 모드에서 락은 붙고
     * 캐시·쿠폰·랭킹만 접속에 실패했다.
     */
    @Bean(destroyMethod = "shutdown")
    public ClientResources lettuceClientResources() {
        Map<String, String> natMap = redisProperties.getNatMap();
        if (natMap.isEmpty()) {
            return DefaultClientResources.create();
        }
        return DefaultClientResources.builder()
                .socketAddressResolver(MappingSocketAddressResolver.create(DnsResolvers.UNRESOLVED,
                        hostAndPort -> {
                            String mapped = natMap.get(hostAndPort.getHostText() + ":" + hostAndPort.getPort());
                            return mapped == null ? hostAndPort : HostAndPort.parse(mapped);
                        }))
                .build();
    }

    @Bean("cacheRedisConnectionFactory")
    @Primary
    public LettuceConnectionFactory cacheRedisConnectionFactory(ClientResources lettuceClientResources) {
        LettucePoolingClientConfiguration.LettucePoolingClientConfigurationBuilder builder = LettucePoolingClientConfiguration.builder()
                .clientResources(lettuceClientResources)
                .poolConfig(new GenericObjectPoolConfig<>() {
                    {
                        setMaxTotal(8); // 캐시용은 적은 커넥션으로 충분
                        setMaxIdle(4);
                        setMinIdle(2);
                        setTestOnBorrow(true);
                        setTestOnReturn(true);
                        setTestWhileIdle(true);
                    }
                })
                .commandTimeout(Duration.ofMillis(2000));

        if (redisProperties.isClusterMode()) {
            // 클러스터 토폴로지 갱신: 장애로 레플리카가 승격돼도 새 마스터를 찾아가게 한다.
            // Lettuce는 기본값으로 토폴로지를 다시 읽지 않는다. 실측에서 마스터를 내리자 그 노드에 있던
            // 캐시 키는 승격이 끝난 뒤에도 60초 동안 한 번도 회복하지 못했다 (Redisson은 기본 갱신으로 회복).
            // - 주기적 갱신: 일정 간격으로 다시 읽음
            // - 적응형 갱신: 연결 실패·MOVED 리다이렉트 같은 신호가 오면 즉시 다시 읽음
            builder.clientOptions(ClusterClientOptions.builder()
                    .topologyRefreshOptions(ClusterTopologyRefreshOptions.builder()
                            .enablePeriodicRefresh(Duration.ofSeconds(30))
                            .enableAllAdaptiveRefreshTriggers()
                            .adaptiveRefreshTriggersTimeout(Duration.ofSeconds(5))
                            .build())
                    .build());
        }
        LettucePoolingClientConfiguration poolConfig = builder.build();

        // 클러스터 환경인지 확인
        if (redisProperties.isClusterMode()) {
            RedisClusterConfiguration clusterConfig = new RedisClusterConfiguration(
                    redisProperties.getClusterNodes());
            clusterConfig.setMaxRedirects(3);
            return new LettuceConnectionFactory(clusterConfig, poolConfig);
        } else {
            // 단일 인스턴스 (테스트 환경)
            RedisStandaloneConfiguration standaloneConfig = new RedisStandaloneConfiguration(
                    redisProperties.getHost(), redisProperties.getPort());
            return new LettuceConnectionFactory(standaloneConfig, poolConfig);
        }
    }

    @Bean("cacheRedisTemplate")
    @Primary
    public RedisTemplate<String, Object> cacheRedisTemplate() {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(cacheRedisConnectionFactory(lettuceClientResources()));

        // Jackson2JsonRedisSerializer 생성 - 타입 정보 보존 설정
        ObjectMapper mapper = objectMapper.copy();
        mapper.activateDefaultTyping(mapper.getPolymorphicTypeValidator(), ObjectMapper.DefaultTyping.NON_FINAL);
        Jackson2JsonRedisSerializer<Object> jsonSerializer = new Jackson2JsonRedisSerializer<>(mapper, Object.class);

        template.setKeySerializer(new StringRedisSerializer());
        template.setValueSerializer(jsonSerializer);
        template.setHashKeySerializer(new StringRedisSerializer());
        template.setHashValueSerializer(jsonSerializer);
        template.setDefaultSerializer(jsonSerializer);
        template.afterPropertiesSet();
        return template;
    }

    @Bean
    @Primary
    public CacheManager cacheManager() {
        // Jackson2JsonRedisSerializer 생성 - 타입 정보 보존 설정
        ObjectMapper mapper = objectMapper.copy();
        mapper.activateDefaultTyping(mapper.getPolymorphicTypeValidator(), ObjectMapper.DefaultTyping.NON_FINAL);
        Jackson2JsonRedisSerializer<Object> jsonSerializer = new Jackson2JsonRedisSerializer<>(mapper, Object.class);

        RedisCacheConfiguration config = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofMillis(defaultTtl))
                .serializeKeysWith(org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair
                        .fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(
                        org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair
                                .fromSerializer(jsonSerializer));

        // transactionAware: 트랜잭션 안의 캐시 삭제·저장을 커밋 후로 미룬다(롤백되면 하지 않는다).
        // 과거에는 재고 차감 트랜잭션 안에서 캐시를 바로 지워, 커밋 전에 들어온 조회가 차감 전 재고를
        // DB에서 읽어 다시 캐시에 넣었다. 커밋 후에도 TTL 동안 틀린 재고가 나갔다(CacheEvictAfterCommitTest).
        return RedisCacheManager.builder(cacheRedisConnectionFactory(lettuceClientResources()))
                .cacheDefaults(config)
                .transactionAware()
                .build();
    }
}