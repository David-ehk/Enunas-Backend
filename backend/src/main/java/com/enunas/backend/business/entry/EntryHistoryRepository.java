package com.enunas.backend.business.entry;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EntryHistoryRepository extends JpaRepository<EntryHistory, Long> {
    List<EntryHistory> findByEntryIdOrderByIdDesc(Long entryId);
}
