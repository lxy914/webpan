package com.liuxy.webpan.album;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface MediaItemRepository extends JpaRepository<MediaItem, Long> {

    Optional<MediaItem> findByMountIdAndRelPath(Long mountId, String relPath);

    List<MediaItem> findByMountIdAndRelPathStartingWith(Long mountId, String relPathPrefix);

    long countByMountId(Long mountId);

    long countByKind(String kind);

    @Modifying
    @Transactional
    @Query("delete from MediaItem m where m.mountId = :mountId and m.scanRun <> :run")
    int deleteStale(@Param("mountId") Long mountId, @Param("run") String run);

    @Modifying
    @Transactional
    @Query("delete from MediaItem m where m.mountId = :mountId")
    int deleteByMount(@Param("mountId") Long mountId);

    @Modifying
    @Transactional
    @Query("delete from MediaItem m where m.mountId = :mountId and (m.relPath = :rel or m.relPath like :relPrefix)")
    int deleteByPathOrChildren(@Param("mountId") Long mountId,
                               @Param("rel") String rel,
                               @Param("relPrefix") String relPrefix);

    @Modifying
    @Transactional
    @Query("update MediaItem m set m.relPath = :newRel, m.name = :newName "
            + "where m.mountId = :mountId and m.relPath = :oldRel")
    int updateFile(@Param("mountId") Long mountId, @Param("oldRel") String oldRel,
                   @Param("newRel") String newRel, @Param("newName") String newName);

    @Modifying
    @Transactional
    @Query("update MediaItem m set m.relPath = concat(:newPrefix, substring(m.relPath, :cut)) "
            + "where m.mountId = :mountId and m.relPath like :oldPrefix")
    int updateChildren(@Param("mountId") Long mountId, @Param("newPrefix") String newPrefix,
                       @Param("cut") int cut, @Param("oldPrefix") String oldPrefix);
}
