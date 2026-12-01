package com.ecommerce.productservice;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import com.ecommerce.productservice.model.Product;
import com.ecommerce.productservice.repository.ProductRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Paging and sorting of {@code GET /api/products} on real MySQL. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductPagingIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private ProductRepository repository;

    @BeforeEach
    void catalogue() {
        repository.deleteAll();
        // Saved in this order, so ids ascend in this order. Two pairs share a price.
        save("Delta", "4.00");
        save("Alpha", "2.00");
        save("Echo", "2.00");
        save("Charlie", "9.00");
        save("Bravo", "4.00");
    }

    private void save(String name, String price) {
        repository.save(Product.builder().name(name).price(new BigDecimal(price)).skuCode("PAGE-" + name).build());
    }

    private JsonNode page(String query) throws Exception {
        String body = mvc.perform(get("/api/products?" + query)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private static List<String> names(JsonNode page) {
        List<String> names = new ArrayList<>();
        page.get("content").forEach(p -> names.add(p.get("name").asString()));
        return names;
    }

    @Test
    void apiDescriptionMarksCatalogueReadsAsPublic() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                // Reads override the global bearer requirement with none; writes keep it.
                .andExpect(jsonPath("$.paths['/api/products'].get.security").isEmpty())
                .andExpect(jsonPath("$.paths['/api/products'].post.security").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/products'].get.parameters[*].name").value(
                        org.hamcrest.Matchers.containsInAnyOrder("page", "size", "sort")));
    }

    @Test
    void defaultIsTheFirst20ByCreationOrder() throws Exception {
        JsonNode page = page("");

        assertThat(names(page)).containsExactly("Delta", "Alpha", "Echo", "Charlie", "Bravo");
        assertThat(page.get("page").asInt()).isZero();
        assertThat(page.get("size").asInt()).isEqualTo(20);
        assertThat(page.get("totalElements").asLong()).isEqualTo(5);
        assertThat(page.get("totalPages").asInt()).isEqualTo(1);
    }

    @Test
    void pagesSplitTheListWithoutGapsOrOverlap() throws Exception {
        JsonNode first = page("size=2&sort=name");
        JsonNode second = page("size=2&sort=name&page=1");
        JsonNode third = page("size=2&sort=name&page=2");

        assertThat(names(first)).containsExactly("Alpha", "Bravo");
        assertThat(names(second)).containsExactly("Charlie", "Delta");
        assertThat(names(third)).containsExactly("Echo");
        assertThat(first.get("totalPages").asInt()).isEqualTo(3);
    }

    @Test
    void equalPricesAreOrderedByIdSoPagesAreStable() throws Exception {
        assertThat(names(page("sort=price"))).containsExactly("Alpha", "Echo", "Delta", "Bravo", "Charlie");
        assertThat(names(page("sort=price,desc"))).containsExactly("Charlie", "Delta", "Bravo", "Alpha", "Echo");
    }

    @Test
    void aPageAfterTheEndIsEmpty() throws Exception {
        JsonNode page = page("page=9");

        assertThat(names(page)).isEmpty();
        assertThat(page.get("totalElements").asLong()).isEqualTo(5);
    }
}
