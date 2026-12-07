package com.ecommerce.configserver;

import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/** Serves the real config-repo/ folder (see the test application.properties). */
@SpringBootTest
@AutoConfigureMockMvc
class ConfigServerApplicationTests {

	@Autowired
	private MockMvc mvc;

	/** Every client gets its own file first (it wins), then the shared one. */
	@ParameterizedTest
	@ValueSource(strings = {"api-gateway", "auth-service", "product-service", "inventory-service",
			"cart-service", "order-service", "payment-service", "notification-service"})
	void servesTheServiceFileAndTheSharedFile(String service) throws Exception {
		mvc.perform(get("/{service}/default", service))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.propertySources", hasSize(2)))
				.andExpect(jsonPath("$.propertySources[0].name", endsWith("/" + service + ".yml")))
				.andExpect(jsonPath("$.propertySources[1].name", endsWith("/application.yml")));
	}

	/** Secrets stay with the services: the server passes the placeholder on instead of a value. */
	@Test
	void passesPlaceholdersThroughUnresolved() throws Exception {
		mvc.perform(get("/order-service/default"))
				.andExpect(jsonPath("$.propertySources[1].source['jwt.secret']").value("${JWT_SECRET}"))
				.andExpect(jsonPath("$.propertySources[1].source['spring.datasource.password']").value("${DB_PASSWORD:}"));
	}

	@Test
	void reportsHealth() throws Exception {
		mvc.perform(get("/actuator/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));
	}

}
