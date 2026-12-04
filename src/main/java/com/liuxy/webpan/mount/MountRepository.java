package com.liuxy.webpan.mount;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface MountRepository extends JpaRepository<Mount, Long> {

    List<Mount> findAllByOrderBySortOrderAscIdAsc();
}
