package com.yuzhi.dts.platform.repository.filling;

import com.yuzhi.dts.platform.domain.filling.FillForm;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface FillFormRepository extends JpaRepository<FillForm, UUID> {
    Optional<FillForm> findByCodeIgnoreCase(String code);

    List<FillForm> findAllByOrderByUpdatedAtDesc();
}
