package vn.rikkei.jobmatch;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class AiMatchTest {

    private static final String VALID_CV =
            "Sinh viên năm cuối ngành CNTT, đã thực tập 6 tháng Java, Spring Boot, MySQL và REST API.";

    static HttpServer fake;
    static volatile int statusCode = 200;
    static volatile String reply = "{}";
    static final AtomicInteger calls = new AtomicInteger(0);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws Exception {
        fake = HttpServer.create(new InetSocketAddress(0), 0);
        fake.createContext("/chat/completions", ex -> {
            calls.incrementAndGet();
            int code = statusCode;
            byte[] b;
            if (code == 200) {
                String json = new ObjectMapper().writeValueAsString(
                        Map.of("choices", List.of(Map.of("message",
                                Map.of("role", "assistant", "content", reply)))));
                b = json.getBytes(StandardCharsets.UTF_8);
            } else {
                b = "{\"error\":\"upstream error\"}".getBytes(StandardCharsets.UTF_8);
            }
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(code, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        fake.start();
        r.add("llm.base-url", () -> "http://localhost:" + fake.getAddress().getPort());
        r.add("llm.api-key", () -> "test-key");
        r.add("llm.model", () -> "test-model");
        r.add("llm.timeout-seconds", () -> "3");
    }

    @AfterAll
    static void stop() {
        if (fake != null) {
            fake.stop(0);
        }
    }

    @BeforeEach
    void reset() {
        statusCode = 200;
        reply = "{}";
        calls.set(0);
    }

    @Autowired
    private MockMvc mvc;

    @Test
    void cvQuaNganTra400KhongGoiLlm() throws Exception {
        mvc.perform(post("/api/ai/match")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cv\":\"Quá ngắn\",\"limit\":2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));

        assertEquals(0, calls.get());
    }

    @Test
    void docJsonTrongMarkdownVaLamSachKetQua() throws Exception {
        reply = """
                Đây là kết quả phân tích:
                ```json
                {
                  "skills": [" Java ", "java", "Spring Boot", "", "SQL"],
                  "level": "fresher",
                  "matches": [
                    {"jobId": 9999, "score": 99, "reason": "Bịa id"},
                    {"jobId": 4, "score": 95, "reason": "Tin đã đóng"},
                    {"jobId": 5, "score": 70.4, "reason": "Khớp SQL"},
                    {"jobId": 1, "score": 120, "reason": "Khớp Java và Spring Boot"},
                    {"jobId": 1, "score": 50, "reason": "Trùng id"},
                    {"jobId": 2, "score": -10, "reason": "Ít khớp"}
                  ]
                }
                ```
                """;

        mvc.perform(post("/api/ai/match")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cv\":\"" + VALID_CV + "\",\"limit\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skills", hasSize(3)))
                .andExpect(jsonPath("$.skills[0]").value("Java"))
                .andExpect(jsonPath("$.skills[1]").value("Spring Boot"))
                .andExpect(jsonPath("$.skills[2]").value("SQL"))
                .andExpect(jsonPath("$.level").value("FRESHER"))
                .andExpect(jsonPath("$.model").value("test-model"))
                .andExpect(jsonPath("$.matches", hasSize(2)))
                .andExpect(jsonPath("$.matches[0].jobId").value(1))
                .andExpect(jsonPath("$.matches[0].title").value("Thực tập sinh Java"))
                .andExpect(jsonPath("$.matches[0].company").value("Rikkei Soft"))
                .andExpect(jsonPath("$.matches[0].score").value(100))
                .andExpect(jsonPath("$.matches[1].jobId").value(5))
                .andExpect(jsonPath("$.matches[1].score").value(70));
    }

    @Test
    void llmTraSaiDinhDangThuLai1LanRoi502() throws Exception {
        reply = "Xin lỗi, tôi không thể trả về JSON";

        mvc.perform(post("/api/ai/match")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cv\":\"" + VALID_CV + "\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.error").value("AI_BAD_OUTPUT"));

        assertEquals(2, calls.get());
    }

    @Test
    void llmBaoLoiHttpTra503AiUnavailable() throws Exception {
        statusCode = 500;

        mvc.perform(post("/api/ai/match")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cv\":\"" + VALID_CV + "\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.error").value("AI_UNAVAILABLE"));

        assertEquals(1, calls.get());
    }
}
