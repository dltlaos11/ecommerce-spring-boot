package kr.hhplus.be.server;

import org.junit.jupiter.api.Test;

import kr.hhplus.be.server.common.test.IntegrationTest;

/**
 * 애플리케이션 컨텍스트가 뜨는지 (컨테이너는 TestcontainersConfiguration이 띄운다)
 *
 * 과거에는 선언만 하고 시작하지 않는 MySQL 컨테이너 필드가 있었고, 머리말은 "@Import 제거"라면서 @Import가 붙어 있었다.
 */
@IntegrationTest
class ServerApplicationTests {

	@Test
	void contextLoads() {
	}
}
