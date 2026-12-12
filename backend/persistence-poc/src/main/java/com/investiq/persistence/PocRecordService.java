package com.investiq.persistence;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PocRecordService {
    private final PocRecordRepository repository;

    public PocRecordService(PocRecordRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public PocRecord commit(PocRecord record) {
        return repository.saveAndFlush(record);
    }

    @Transactional
    public void rollbackAndThrow(PocRecord record) {
        repository.saveAndFlush(record);
        throw new IllegalStateException("intentional rollback");
    }
}
