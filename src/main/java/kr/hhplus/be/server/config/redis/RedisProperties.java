package kr.hhplus.be.server.config.redis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import lombok.Data;

/**
 * Redis 설정 Properties
 * 
 * YAML 배열을 안전하게 읽기 위한 @ConfigurationProperties 방식
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.redis")
public class RedisProperties {
    
    /**
     * 클러스터 노드 목록
     */
    private List<String> clusterNodes = new ArrayList<>();
    
    /**
     * 단일 호스트 (클러스터가 아닐 때 사용)
     */
    private String host = "localhost";
    
    /**
     * 단일 포트 (클러스터가 아닐 때 사용)
     */
    private int port = 6379;
    
    /**
     * 클러스터 노드 주소 변환표 (로컬 개발용). 키: 클러스터가 알려주는 주소, 값: 앱이 실제로 접속할 주소
     *
     * 클러스터 클라이언트는 노드가 알려준 주소(cluster-announce-ip)로 직접 재접속한다.
     * 로컬에서는 그 주소가 도커 내부 네트워크(172.18.x)라 도커 밖(macOS)의 앱은 닿지 못하므로,
     * localhost의 공개 포트로 바꿔 접속한다. 운영에서는 앱이 같은 네트워크에 있어 비워 둔다.
     * Redisson(분산락)과 Lettuce(캐시·쿠폰·랭킹)가 이 표 하나를 함께 쓴다.
     */
    private Map<String, String> natMap = new HashMap<>();

    /**
     * 클러스터 모드가 활성화되었는지 확인
     */
    public boolean isClusterMode() {
        return clusterNodes != null && !clusterNodes.isEmpty();
    }
}