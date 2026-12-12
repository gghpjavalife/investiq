package com.investiq.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

@SpringBootTest
class PersistenceCompatibilityTests {
    @Autowired
    private PocRecordRepository repository;

    @Autowired
    private PocRecordService service;

    @Autowired
    private DataSource dataSource;

    @BeforeEach
    void clean() {
        repository.deleteAll();
        repository.flush();
    }

    @Test
    void basicCrudAndTransactionCommit() {
        PocRecord saved = service.commit(new PocRecord("alpha", "equity"));
        assertThat(saved.getId()).isNotNull();
        assertThat(repository.findById(saved.getId())).isPresent();

        saved.setCategory("bond");
        repository.saveAndFlush(saved);
        assertThat(repository.findById(saved.getId()).orElseThrow().getCategory()).isEqualTo("bond");

        repository.deleteById(saved.getId());
        repository.flush();
        assertThat(repository.findById(saved.getId())).isEmpty();
    }

    @Test
    void transactionRollback() {
        assertThatThrownBy(() -> service.rollbackAndThrow(new PocRecord("rolled-back", "test")))
            .isInstanceOf(IllegalStateException.class);
        assertThat(repository.findAll()).noneMatch(record -> "rolled-back".equals(record.getName()));
    }

    @Test
    void paginationAndSorting() {
        repository.saveAll(List.of(
            new PocRecord("charlie", "equity"),
            new PocRecord("alpha", "equity"),
            new PocRecord("bravo", "bond")
        ));
        repository.flush();

        var page = repository.findAll(PageRequest.of(0, 2, Sort.by("name").ascending()));
        assertThat(page.getContent()).extracting(PocRecord::getName)
            .containsExactly("alpha", "bravo");
        assertThat(page.getTotalElements()).isEqualTo(3);
    }

    @Test
    void uniqueConstraint() {
        repository.saveAndFlush(new PocRecord("duplicate", "equity"));
        assertThatThrownBy(() -> repository.saveAndFlush(new PocRecord("duplicate", "bond")))
            .isInstanceOfAny(DataIntegrityViolationException.class,
                org.springframework.orm.jpa.JpaSystemException.class);
    }

    @Test
    void concurrentAccessCreatesIndependentRecords() throws Exception {
        int workerCount = 8;
        ExecutorService executor = Executors.newFixedThreadPool(workerCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<PocRecord>> futures = new ArrayList<>();

        for (int i = 0; i < workerCount; i++) {
            int index = i;
            futures.add(executor.submit(() -> {
                start.await();
                return service.commit(new PocRecord("worker-" + index, "equity"));
            }));
        }

        start.countDown();
        for (Future<PocRecord> future : futures) {
            assertThat(future.get()).isNotNull();
        }
        executor.shutdown();
        assertThat(repository.count()).isEqualTo(workerCount);
    }

    @Test
    void connectionCanBeReopenedAfterClose() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.isValid(2)).isTrue();
        }
        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.isValid(2)).isTrue();
        }
    }
}
