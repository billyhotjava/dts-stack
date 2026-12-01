package com.yuzhi.dts.admin.repository;

import com.yuzhi.dts.admin.domain.AdminDeptUnificationState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AdminDeptUnificationStateRepository extends JpaRepository<AdminDeptUnificationState, Long> {}
