package kr.hhplus.be.server.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import lombok.extern.slf4j.Slf4j;

/**
 * 기동 시 DB 초기화 (local, loadtest 전용)
 *
 * 과거 ddl-auto=create-drop이 하던 "매 기동마다 빈 DB" 동작을 Flyway로 유지한다.
 * 차이는 스키마의 출처다. 이제 테이블·제약은 엔티티가 아니라 마이그레이션 스크립트가 만든다.
 *
 * app.db.reset-on-start=true일 때만 등록되며, 운영 설정에서는 켜지 않는다
 * (켜더라도 spring.flyway.clean-disabled 기본값 true가 clean을 막는다).
 */
@Slf4j
@Configuration
@ConditionalOnProperty(name = "app.db.reset-on-start", havingValue = "true")
public class FlywayResetConfig {

    @Bean
    public FlywayMigrationStrategy cleanThenMigrate() {
        return flyway -> {
            log.warn("app.db.reset-on-start=true: DB를 비우고 마이그레이션을 다시 적용합니다");
            flyway.clean();
            flyway.migrate();
        };
    }
}
