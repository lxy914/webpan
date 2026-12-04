package com.liuxy.webpan.recycle;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface RecycleItemRepository extends JpaRepository<RecycleItem, Long> {

    List<RecycleItem> findAllByOrderByDeletedAtDesc();

    List<RecycleItem> findByDeletedAtBefore(LocalDateTime time);
}
