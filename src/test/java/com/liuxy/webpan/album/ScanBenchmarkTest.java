package com.liuxy.webpan.album;

import com.liuxy.webpan.mount.Mount;
import com.liuxy.webpan.mount.MountRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 手工基准（默认不执行）：把同一份真实数据库副本放在 target/bench 下，
 * 连续跑几轮定时扫描，输出每轮耗时与该轮造成的行写入数（SQLite total_changes）。
 * 运行：mvn -o test -Dtest=ScanBenchmarkTest -Dbench=true
 */
@SpringBootTest(properties = {
        "webpan.data-dir=./target/bench",
        "webpan.album-auto-scan=false",
        "webpan.album-periodic-scan=false",
        "webpan.album-pregenerate-thumbnails=false",
        "webpan.album-watch=false",
        // total_changes() 是逐连接累加的，多连接会让“本轮写了多少行”失真，这里固定单连接只为取指标
        "spring.datasource.hikari.maximum-pool-size=1"
})
@EnabledIfSystemProperty(named = "bench", matches = "true")
class ScanBenchmarkTest {

    @Autowired
    MediaScanner scanner;
    @Autowired
    MountRepository mountRepository;
    @Autowired
    MediaItemRepository mediaItemRepository;
    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void measureRounds() throws Exception {
        Mount mount = mountRepository.findAll().stream().findFirst().orElseThrow();
        System.out.println("BENCH mount=" + mount.getName() + " rows=" + mediaItemRepository.countByMountId(mount.getId()));
        for (int round = 1; round <= 3; round++) {
            long before = totalChanges();
            long t0 = System.nanoTime();
            scanner.scanAsync(mount.getId());
            long deadline = System.currentTimeMillis() + 600_000;
            while (scanner.isRunning(mount.getId()) && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
            double seconds = (System.nanoTime() - t0) / 1e9;
            long writes = totalChanges() - before;
            System.out.printf("BENCH round %d: %.1f s, 行写入=%d, phase=%s%n",
                    round, seconds, writes, scanner.status(mount.getId()).phase());
            System.out.println("BENCH detail " + scanner.status(mount.getId()));
            Thread.sleep(300);
        }
    }

    private long totalChanges() {
        Long v = jdbcTemplate.queryForObject("select total_changes()", Long.class);
        return v == null ? 0L : v;
    }
}
