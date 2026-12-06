package com.liuxy.webpan.album;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

public interface MediaItemRepository extends JpaRepository<MediaItem, Long> {

    long countByMountId(Long mountId);

    /**
     * 一次分组查询得到各类型的条目数（替代逐类型的全表 count）。
     */
    @Query("select m.kind, count(m) from MediaItem m group by m.kind")
    List<Object[]> countGroupByKind();

    /** 该挂载已索引的全部相对路径（诊断与测试用） */
    @Query("select m.relPath from MediaItem m where m.mountId = :mountId")
    List<String> findRelPaths(@Param("mountId") long mountId);

    /**
     * 一次分组查询得到各挂载的条目数。/api/mounts 会被前端轮询，
     * 逐挂载 count 会变成每个挂载一次索引扫描。
     */
    @Query("select m.mountId, count(m) from MediaItem m group by m.mountId")
    List<Object[]> countGroupByMount();

    /**
     * 载入某个目录直接包含的媒体条目（走 idx_media_mount_parent，只回一个目录的行）。
     * 用最小投影而非实体：避免上万实体进入持久化上下文造成的内存与脏检查开销。
     */
    @Query("select new com.liuxy.webpan.album.MediaIndexRow(m.id, m.name, m.fileSize, m.fileModified, m.takenAt) "
            + "from MediaItem m where m.mountId = :mountId and m.parentPath = :parentPath")
    List<MediaIndexRow> findInDir(@Param("mountId") long mountId, @Param("parentPath") String parentPath);

    /** 定向更新变更条目：主键定位，1 条 UPDATE，不需要 SELECT 也不需要 merge */
    @Modifying
    @Transactional
    @Query("update MediaItem m set m.name = :name, m.kind = :kind, m.mimeType = :mimeType, "
            + "m.parentPath = :parentPath, m.fileSize = :fileSize, m.fileModified = :fileModified, "
            + "m.takenAt = :takenAt, m.takenSource = :takenSource, m.width = :width, m.height = :height, "
            + "m.durationMs = :durationMs, m.orientation = :orientation where m.id = :id")
    int updateIndex(@Param("id") Long id, @Param("name") String name, @Param("kind") String kind,
                    @Param("mimeType") String mimeType, @Param("parentPath") String parentPath,
                    @Param("fileSize") long fileSize, @Param("fileModified") LocalDateTime fileModified,
                    @Param("takenAt") LocalDateTime takenAt, @Param("takenSource") String takenSource,
                    @Param("width") Integer width, @Param("height") Integer height,
                    @Param("durationMs") Long durationMs, @Param("orientation") Integer orientation);

    /** 按主键批量删除已不存在的条目（分块由调用方控制，避免超出 SQLite 变量数上限） */
    @Modifying
    @Transactional
    @Query("delete from MediaItem m where m.id in :ids")
    int deleteByIds(@Param("ids") Collection<Long> ids);

    /**
     * 删除整个目录（含子目录）下的媒体条目，用于清理已消失的目录。
     * prefix 需由调用方做 LIKE 转义并使用 '!' 作为转义符。
     */
    @Modifying
    @Transactional
    @Query("delete from MediaItem m where m.mountId = :mountId "
            + "and (m.parentPath = :dir or m.parentPath like :prefix escape '!')")
    int deleteUnderDir(@Param("mountId") long mountId, @Param("dir") String dir,
                       @Param("prefix") String prefix);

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

    /** parentPath 需要与 relPath 同步变更（移动文件时所在目录会变） */
    @Modifying
    @Transactional
    @Query("update MediaItem m set m.relPath = :newRel, m.name = :newName, m.parentPath = :newParent "
            + "where m.mountId = :mountId and m.relPath = :oldRel")
    int updateFile(@Param("mountId") Long mountId, @Param("oldRel") String oldRel,
                   @Param("newRel") String newRel, @Param("newName") String newName,
                   @Param("newParent") String newParent);

    /** 目录整体移动/改名：所有子孙行的 relPath 与 parentPath 按同一规则前缀替换 */
    @Modifying
    @Transactional
    @Query("update MediaItem m set m.relPath = concat(:newPrefix, substring(m.relPath, :cut)), "
            + "m.parentPath = concat(:newPrefix, substring(m.parentPath, :cut)) "
            + "where m.mountId = :mountId and m.relPath like :oldPrefix")
    int updateChildren(@Param("mountId") Long mountId, @Param("newPrefix") String newPrefix,
                       @Param("cut") int cut, @Param("oldPrefix") String oldPrefix);
}
