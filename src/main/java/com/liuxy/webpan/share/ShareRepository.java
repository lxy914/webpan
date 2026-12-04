package com.liuxy.webpan.share;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface ShareRepository extends JpaRepository<Share, Long> {

    Optional<Share> findByToken(String token);

    List<Share> findAllByOrderByCreatedAtDesc();

    @Modifying
    @Transactional
    @Query("delete from Share s where s.virtualPath = :vp or s.virtualPath like :prefix")
    int deleteByPath(@Param("vp") String virtualPath, @Param("prefix") String prefix);
}
