package lab.ticket;

import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.jayway.jsonpath.JsonPath;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
class TicketMySqlTest {
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private WebApplicationContext context;
    @Autowired
    private InsertBarrier insertBarrier;

    private MockMvc mvc;
    private String applicationId;

    @BeforeEach
    void setUp() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class))
                .isEqualTo("loopforge_ticket_lab");
        String version = jdbc.queryForObject("SELECT VERSION()", String.class);
        assertThat(version).startsWith("8.").doesNotContainIgnoringCase("MariaDB");
        System.out.println("database=loopforge_ticket_lab server_version=" + version);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        applicationId = UUID.randomUUID().toString();
        assertThat(rowCount()).isZero();
    }

    @Test
    void firstSubmissionCreatesOneRow() throws Exception {
        Submission created = submit(2);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.created()).isTrue();
        assertSingleStoredTicket("first", created);
    }

    @Test
    void sequentialRequestsReturnTheSameTicket() throws Exception {
        Submission first = submit(2);
        Submission repeat = submit(2);
        assertReplay(first, repeat);
        assertSingleStoredTicket("sequential", first, repeat);

        int conflict = mvc.perform(post("/api/missing-item-tickets")
                        .contentType(MediaType.APPLICATION_JSON).content(body(3)))
                .andReturn().getResponse().getStatus();
        assertThat(conflict).isEqualTo(409);
        assertSingleStoredTicket("after 409", first, repeat);
    }

    @Test
    void concurrentRequestsReturnTheSameTicket() throws Exception {
        // Synchronize the independent requests inside MyBatis, immediately before both INSERTs.
        insertBarrier.gate.set(new CyclicBarrier(2));
        try (var clients = Executors.newFixedThreadPool(2)) {
            var first = clients.submit(() -> submit(2));
            var second = clients.submit(() -> submit(2));
            Submission left = first.get(20, TimeUnit.SECONDS);
            Submission right = second.get(20, TimeUnit.SECONDS);

            assertThat(left.status()).isIn(200, 201);
            Submission created = left.status() == 201 ? left : right;
            Submission replay = left.status() == 201 ? right : left;
            assertReplay(created, replay);
            assertSingleStoredTicket("concurrent", left, right);
        } finally {
            insertBarrier.gate.set(null);
        }
    }

    private void assertReplay(Submission created, Submission replay) {
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.created()).isTrue();
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.created()).isFalse();
        assertThat(replay.ticketNo()).isEqualTo(created.ticketNo());
    }

    private void assertSingleStoredTicket(String scenario, Submission... responses) {
        int rows = rowCount();
        assertThat(rows).isEqualTo(1);
        Long storedId = jdbc.queryForObject(
                "SELECT id FROM missing_item_ticket WHERE application_id = ?", Long.class, applicationId);
        assertThat(jdbc.queryForObject("SELECT missing_quantity FROM missing_item_ticket WHERE application_id = ?",
                Integer.class, applicationId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT order_line_id FROM missing_item_ticket WHERE application_id = ?",
                Long.class, applicationId)).isEqualTo(1001L);
        for (Submission response : responses) {
            assertThat(response.ticketNo()).isEqualTo(storedId);
        }
        System.out.printf("%s application=%s before=0 rows=%d storedId=%d responses=%s%n",
                scenario, applicationId, rows, storedId, java.util.Arrays.toString(responses));
    }

    private int rowCount() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM missing_item_ticket WHERE application_id = ?",
                Integer.class, applicationId);
    }

    private Submission submit(int quantity) throws Exception {
        var response = mvc.perform(post("/api/missing-item-tickets")
                        .contentType(MediaType.APPLICATION_JSON).content(body(quantity)))
                .andReturn().getResponse();
        var json = JsonPath.parse(response.getContentAsString());
        Number ticketNo = json.read("$.ticketNo");
        return new Submission(response.getStatus(), ticketNo.longValue(), json.read("$.created"));
    }

    private String body(int quantity) {
        return """
                {"applicationId":"%s","orderLineId":1001,"missingQuantity":%d}
                """.formatted(applicationId, quantity);
    }

    private record Submission(int status, long ticketNo, boolean created) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {
        @Bean
        InsertBarrier insertBarrier() {
            return new InsertBarrier();
        }
    }

    @Intercepts(@Signature(type = Executor.class, method = "update",
            args = {MappedStatement.class, Object.class}))
    static class InsertBarrier implements Interceptor {
        final AtomicReference<CyclicBarrier> gate = new AtomicReference<>();

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            CyclicBarrier barrier = gate.get();
            MappedStatement statement = (MappedStatement) invocation.getArgs()[0];
            if (barrier != null && statement.getId().equals(TicketMapper.class.getName() + ".insert")) {
                barrier.await(10, TimeUnit.SECONDS);
            }
            return invocation.proceed();
        }
    }
}
