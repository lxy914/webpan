package com.liuxy.webpan.playback;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PlaybackProgressRepository extends JpaRepository<PlaybackProgress, Long> {

    Optional<PlaybackProgress> findByVirtualPath(String virtualPath);
}
