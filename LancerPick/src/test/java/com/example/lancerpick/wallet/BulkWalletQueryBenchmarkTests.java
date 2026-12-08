package com.example.lancerpick.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.example.lancerpick.admin.repository.AdminFinanceQueries;
import com.example.lancerpick.admin.repository.AdminFinanceQueries.TopupFilter;
import com.example.lancerpick.support.IntegrationTest;
import com.example.lancerpick.wallet.entity.WalletTopupStatus;
import com.example.lancerpick.wallet.service.WalletQueryService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 100만 건 대량 데이터 실험(docs/change-history.md#bulk-topup-1m)의 조회 측정. 배경 데이터는
 * docs/sql/bulk-wallet-topups-seed.sql로 미리 넣는다. 데이터를 바꾸지 않는 읽기 전용 측정이다.
 *
 * <p>측정 구간은 실제 Spring 빈(관리자 충전 조회 저장소, 지갑 내역 서비스)의 메서드 호출이다. HTTP·인증·직렬화는
 * 포함하지 않는다. 같은 SQL의 실행 계획은 EXPLAIN ANALYZE로 함께 남긴다.
 */
@IntegrationTest
@EnabledIfEnvironmentVariable(named = "BULK_QUERY_BENCHMARK", matches = "true")
class BulkWalletQueryBenchmarkTests {
    static final long HEAVY_MEMBER = 90_000_001L;
    static final long TYPICAL_MEMBER = 90_050_000L;
    static final int WARMUP = 3;
    static final int RUNS = 20;
    static final int SIZE = 20;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    AdminFinanceQueries finance;

    @Autowired
    WalletQueryService wallets;

    record Case(String area, String name, String sql, Supplier<Object> call) {}

    @Test
    void measureListQueriesOnBulkData() throws Exception {
        assumeTrue(
                jdbc.queryForObject("SELECT COUNT(*) FROM members WHERE id=?", Long.class, HEAVY_MEMBER) == 1,
                "bulk seed is missing");
        String label = System.getenv().getOrDefault("BULK_QUERY_LABEL", "current");
        assertThat(label).matches("[A-Za-z0-9_-]+");
        long background = jdbc.queryForObject("SELECT COUNT(*) FROM wallet_topups", Long.class);
        long entries = jdbc.queryForObject("SELECT COUNT(*) FROM wallet_entries", Long.class);

        String topupColumns = "select wt1_0.id,wt1_0.member_id,wt1_0.amount,wt1_0.status,wt1_0.last_error_code,"
                + "wt1_0.recovery_attempt_count,wt1_0.created_at,wt1_0.processing_started_at,"
                + "wt1_0.next_recovery_at,wt1_0.recovery_lease_until,wt1_0.completed_at,"
                + "wt1_0.payment_key is not null from wallet_topups wt1_0 ";
        String order = " order by wt1_0.created_at desc,wt1_0.id desc limit ";
        String history = "select we1_0.id,we1_0.amount_delta,we1_0.balance_after,we1_0.created_at,we1_0.event_key,"
                + "we1_0.member_id,we1_0.payment_id,we1_0.topup_id,we1_0.type,p1_0.order_id from"
                + " wallet_entries we1_0 left join payments p1_0 on p1_0.id=we1_0.payment_id where"
                + " we1_0.member_id=%d order by we1_0.created_at desc,we1_0.id desc limit %d,%d";

        var all = new TopupFilter(null, null);
        var completed = new TopupFilter(null, WalletTopupStatus.COMPLETED);
        var unknown = new TopupFilter(null, WalletTopupStatus.UNKNOWN);
        var heavy = new TopupFilter(HEAVY_MEMBER, null);
        var cases = List.of(
                new Case(
                        "admin_topups",
                        "count_all",
                        "select count(wt1_0.id) from wallet_topups wt1_0",
                        () -> finance.countTopups(all)),
                new Case(
                        "admin_topups",
                        "list_all_page0",
                        topupColumns.trim() + order + "0,20",
                        () -> finance.topups(all, 0, SIZE)),
                new Case(
                        "admin_topups",
                        "list_all_offset10000",
                        topupColumns + order + "10000,20",
                        () -> finance.topups(all, 10_000, SIZE)),
                new Case(
                        "admin_topups",
                        "count_completed",
                        "select count(wt1_0.id) from wallet_topups wt1_0 where wt1_0.status='COMPLETED'",
                        () -> finance.countTopups(completed)),
                new Case(
                        "admin_topups",
                        "list_completed_page0",
                        topupColumns + "where wt1_0.status='COMPLETED'" + order + "0,20",
                        () -> finance.topups(completed, 0, SIZE)),
                new Case(
                        "admin_topups",
                        "count_unknown_dashboard",
                        "select count(wt1_0.id) from wallet_topups wt1_0 where wt1_0.status='UNKNOWN'",
                        () -> finance.countTopups(unknown)),
                new Case(
                        "admin_topups",
                        "list_unknown_page0",
                        topupColumns + "where wt1_0.status='UNKNOWN'" + order + "0,20",
                        () -> finance.topups(unknown, 0, SIZE)),
                new Case(
                        "admin_topups",
                        "list_heavy_member_page0",
                        topupColumns + "where wt1_0.member_id=" + HEAVY_MEMBER + order + "0,20",
                        () -> finance.topups(heavy, 0, SIZE)),
                new Case(
                        "admin_topups",
                        "list_heavy_member_offset10000",
                        topupColumns + "where wt1_0.member_id=" + HEAVY_MEMBER + order + "10000,20",
                        () -> finance.topups(heavy, 10_000, SIZE)),
                new Case(
                        "wallet_history",
                        "heavy_member_page0",
                        String.format(Locale.ROOT, history, HEAVY_MEMBER, 0, SIZE),
                        () -> wallets.getEntries(HEAVY_MEMBER, 0, SIZE)),
                new Case(
                        "wallet_history",
                        "heavy_member_page500",
                        String.format(Locale.ROOT, history, HEAVY_MEMBER, 500 * SIZE, SIZE),
                        () -> wallets.getEntries(HEAVY_MEMBER, 500, SIZE)),
                new Case(
                        "wallet_history",
                        "heavy_member_last_page",
                        String.format(Locale.ROOT, history, HEAVY_MEMBER, 2420 * SIZE, SIZE),
                        () -> wallets.getEntries(HEAVY_MEMBER, 2420, SIZE)),
                new Case(
                        "wallet_history",
                        "typical_member_page0",
                        String.format(Locale.ROOT, history, TYPICAL_MEMBER, 0, SIZE),
                        () -> wallets.getEntries(TYPICAL_MEMBER, 0, SIZE)));

        var csv = new ArrayList<String>();
        csv.add("label,background_topups,wallet_entries,area,case,runs,p50_ms,p95_ms,max_ms,"
                + "plan_rows_read,plan_access");
        var plans = new ArrayList<String>();
        for (var item : cases) {
            for (int i = 0; i < WARMUP; i++) assertThat(item.call().get()).isNotNull();
            double[] samples = new double[RUNS];
            for (int i = 0; i < RUNS; i++) {
                long started = System.nanoTime();
                assertThat(item.call().get()).isNotNull();
                samples[i] = (System.nanoTime() - started) / 1e6;
            }
            Arrays.sort(samples);
            String plan = String.join("\n", jdbc.queryForList("EXPLAIN ANALYZE " + item.sql(), String.class));
            plans.add("## " + item.area() + "/" + item.name() + "\n" + item.sql() + "\n" + plan + "\n");
            csv.add(String.format(
                    Locale.ROOT,
                    "%s,%d,%d,%s,%s,%d,%.3f,%.3f,%.3f,%d,%s",
                    label,
                    background,
                    entries,
                    item.area(),
                    item.name(),
                    RUNS,
                    nearestRank(samples, 0.50),
                    nearestRank(samples, 0.95),
                    samples[RUNS - 1],
                    rowsRead(plan),
                    access(plan)));
        }
        Path dir = Path.of("build/reports/bulk-topup");
        Files.createDirectories(dir);
        Files.write(dir.resolve("queries-" + label + ".csv"), csv);
        Files.writeString(dir.resolve("queries-" + label + "-plans.txt"), String.join("\n", plans));
    }

    static double nearestRank(double[] sorted, double percentile) {
        int rank = (int) Math.ceil(percentile * sorted.length);
        return sorted[Math.max(0, rank - 1)];
    }

    /** 가장 바깥 접근 경로(테이블·인덱스 스캔) 줄에서 읽은 행 수를 합친다. */
    static long rowsRead(String plan) {
        long total = 0;
        for (String line : plan.split("\n")) {
            if (!line.contains("scan on") && !line.contains("lookup on")) continue;
            var matcher = java.util.regex.Pattern.compile("actual time=[^ ]+ rows=([0-9.e+]+) loops=([0-9]+)")
                    .matcher(line);
            if (matcher.find())
                total += (long) (Double.parseDouble(matcher.group(1)) * Long.parseLong(matcher.group(2)));
        }
        return total;
    }

    static String access(String plan) {
        var parts = new ArrayList<String>();
        for (String line : plan.split("\n")) {
            String trimmed = line.trim().replaceFirst("^-> ", "");
            if (trimmed.startsWith("Sort")) parts.add("sort");
            if (trimmed.contains("scan on") || trimmed.contains("lookup on")) {
                var matcher = java.util.regex.Pattern.compile("^(.*?) on \\w+ (?:using (\\w+))?")
                        .matcher(trimmed);
                if (matcher.find())
                    parts.add((matcher.group(1) + (matcher.group(2) == null ? "" : " " + matcher.group(2)))
                            .replace(' ', '_'));
            }
        }
        return String.join("|", parts);
    }
}
