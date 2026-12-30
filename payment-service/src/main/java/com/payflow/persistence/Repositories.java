package com.payflow.persistence;

import com.payflow.kernel.PaymentStatus;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface AccountRepository extends JpaRepository<AccountEntity, UUID> {
    @Query(value = "select a.id as id, p.code as participant, a.name as name, a.currency as currency, " +
            "a.balance as balance, a.reserved_balance as reservedBalance " +
            "from accounts a join participants p on p.id = a.participant_id", nativeQuery = true)
    List<AccountWithParticipant> findAllWithParticipants();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AccountEntity a where a.id in :ids order by a.id")
    List<AccountEntity> findLockedByIds(@Param("ids") List<UUID> ids);
    @Query(value = "select p.code from participants p join accounts a on a.participant_id = p.id where a.id = :accountId", nativeQuery = true)
    String participantCode(@Param("accountId") UUID accountId);
}

interface AccountWithParticipant {
    UUID getId();
    String getParticipant();
    String getName();
    String getCurrency();
    BigDecimal getBalance();
    BigDecimal getReservedBalance();
}

interface PaymentRepository extends JpaRepository<PaymentEntity, UUID> {
    Optional<PaymentEntity> findByIdempotencyKey(String idempotencyKey);
    Optional<PaymentEntity> findByExternalPaymentId(String externalPaymentId);
    List<PaymentEntity> findAllByOrderByCreatedAtDesc();
    @Query("select p from PaymentEntity p where p.status in :statuses and p.createdAt >= :start and p.createdAt < :end")
    List<PaymentEntity> findForDate(@Param("statuses") List<PaymentStatus> statuses, @Param("start") Instant start, @Param("end") Instant end);
    boolean existsByStatusIn(List<PaymentStatus> statuses);
}

interface PaymentTimelineRepository extends JpaRepository<PaymentTimelineEntity, Long> {
    List<PaymentTimelineEntity> findByPaymentIdOrderByOccurredAtAscIdAsc(UUID paymentId);
}

interface JournalTransactionRepository extends JpaRepository<JournalTransactionEntity, UUID> {
    List<JournalTransactionEntity> findByPaymentIdOrderByCreatedAt(UUID paymentId);
}

interface LedgerEntryRepository extends JpaRepository<LedgerEntryEntity, UUID> {
    List<LedgerEntryEntity> findByJournalIdOrderByCreatedAt(UUID journalId);
    List<LedgerEntryEntity> findByAccountIdOrderByCreatedAt(UUID accountId);
    Slice<LedgerEntryEntity> findAllByOrderByCreatedAtDescIdDesc(Pageable page);
    Slice<LedgerEntryEntity> findByAccountIdOrderByCreatedAtDescIdDesc(UUID accountId, Pageable page);
    @Query("select e from LedgerEntryEntity e where e.journalId in :journalIds order by e.createdAt")
    List<LedgerEntryEntity> findByJournalIds(@Param("journalIds") List<UUID> journalIds);
    @Query(value = "select a.id, a.balance, coalesce(sum(case when e.direction = 'CREDIT' then e.amount else -e.amount end), cast(0 as numeric(19,2))) " +
            "from accounts a left join ledger_entries e on e.account_id = a.id " +
            "group by a.id", nativeQuery = true)
    List<Object[]> balanceProjectionByAccount();
    @Query(value = "select p.code, sum(case when e.direction = 'CREDIT' then e.amount else -e.amount end) " +
            "from ledger_entries e join journal_transactions j on j.id = e.journal_id " +
            "join accounts a on a.id = e.account_id join participants p on p.id = a.participant_id " +
            "where j.type in ('PAYMENT', 'REVERSAL') and e.created_at >= :start and e.created_at < :end " +
            "group by p.code", nativeQuery = true)
    List<Object[]> netPositions(@Param("start") Instant start, @Param("end") Instant end);
}

interface ReversalRepository extends JpaRepository<ReversalEntity, UUID> {
    Optional<ReversalEntity> findByIdempotencyKey(String idempotencyKey);
    Optional<ReversalEntity> findByPaymentId(UUID paymentId);
}

interface AuditRecordRepository extends JpaRepository<AuditRecordEntity, Long> {}

interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, UUID> {
    // -2 is Hibernate's SKIP LOCKED: another publisher skips rows being sent instead of resending or waiting.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    List<OutboxEventEntity> findTop100ByPublishedAtIsNullOrderByOccurredAt();
    long countByPublishedAtIsNull();
}

interface ProcessedEventRepository extends JpaRepository<ProcessedEventEntity, UUID> {}

interface SettlementWindowRepository extends JpaRepository<SettlementWindowEntity, UUID> {
    Optional<SettlementWindowEntity> findByBusinessDateAndCurrency(java.time.LocalDate date, String currency);
    List<SettlementWindowEntity> findAllByOrderByBusinessDateDesc();
}

interface SettlementPositionRepository extends JpaRepository<SettlementPositionEntity, UUID> {
    List<SettlementPositionEntity> findByWindowIdOrderByParticipantCode(UUID windowId);
    List<SettlementPositionEntity> findAllByOrderByWindowIdAscParticipantCodeAsc();
}

interface ReconciliationRunRepository extends JpaRepository<ReconciliationRunEntity, UUID> {
    Optional<ReconciliationRunEntity> findByInputHash(String inputHash);
    List<ReconciliationRunEntity> findAllByOrderByCreatedAtDesc();
}

interface ReconciliationRunBreakCount {
    UUID getRunId();
    long getBreakCount();
}

interface ReconciliationBreakRepository extends JpaRepository<ReconciliationBreakEntity, UUID> {
    Optional<ReconciliationBreakEntity> findByDedupeKey(String dedupeKey);
    List<ReconciliationBreakEntity> findAllByOrderByCreatedAtDesc();
    @Query("select b, r from ReconciliationBreakEntity b left join BreakResolutionEntity r on r.breakId = b.id " +
            "order by b.createdAt desc, b.id asc, r.createdAt asc, r.id asc")
    List<Object[]> findAllWithResolutionHistory();
    long countByStatus(String status);
}

interface ReconciliationRunBreakRepository extends JpaRepository<ReconciliationRunBreakEntity, ReconciliationRunBreakId> {
    long countByRunId(UUID runId);
    @Query(value = "select rb.run_id as runId, count(rb.break_id) as breakCount " +
            "from reconciliation_run_breaks rb group by rb.run_id", nativeQuery = true)
    List<ReconciliationRunBreakCount> countByRuns();
}

interface BreakResolutionRepository extends JpaRepository<BreakResolutionEntity, UUID> {
    List<BreakResolutionEntity> findByBreakIdOrderByCreatedAt(UUID breakId);
}
