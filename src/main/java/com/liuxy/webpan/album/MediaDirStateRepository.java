package com.liuxy.webpan.album;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

public interface MediaDirStateRepository extends JpaRepository<MediaDirState, Long> {

    /** 一次性载入某挂载的全部目录指纹（目录数量远小于文件数量，可全量进内存） */
    @Query("select new com.liuxy.webpan.album.DirSnapshot(d.id, d.relPath, d.dirModified, d.entryCount, d.childDirCount) "
            + "from MediaDirState d where d.mountId = :mountId")
    List<DirSnapshot> findSnapshots(@Param("mountId") long mountId);

    /** 载入某个目录及其子孙目录的指纹，用于事件触发的子树同步（prefix 由调用方做 LIKE 转义并用 '!' 转义符） */
    @Query("select new com.liuxy.webpan.album.DirSnapshot(d.id, d.relPath, d.dirModified, d.entryCount, d.childDirCount) "
            + "from MediaDirState d where d.mountId = :mountId "
            + "and (d.relPath = :dir or d.relPath like :prefix escape '!')")
    List<DirSnapshot> findSnapshotsUnder(@Param("mountId") long mountId, @Param("dir") String dir,
                                         @Param("prefix") String prefix);

    /** 定向更新快照，避免 merge 带来的额外 SELECT */
    @Modifying
    @Transactional
    @Query("update MediaDirState d set d.dirModified = :dirModified, d.entryCount = :entryCount, "
            + "d.childDirCount = :childDirCount, d.checkedAt = :checkedAt where d.id = :id")
    int touch(@Param("id") Long id, @Param("dirModified") LocalDateTime dirModified,
              @Param("entryCount") int entryCount, @Param("childDirCount") int childDirCount,
              @Param("checkedAt") LocalDateTime checkedAt);

    @Modifying
    @Transactional
    @Query("delete from MediaDirState d where d.mountId = :mountId")
    int deleteByMount(@Param("mountId") long mountId);

    @Modifying
    @Transactional
    @Query("delete from MediaDirState d where d.id in :ids")
    int deleteByIds(@Param("ids") Collection<Long> ids);
}
