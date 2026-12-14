package com.civic.complaints.repository;

import com.civic.complaints.entity.PriorityLevel;
import com.civic.complaints.entity.SlaPolicy;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SlaPolicyRepository extends JpaRepository<SlaPolicy, UUID>, JpaSpecificationExecutor<SlaPolicy> {
    List<SlaPolicy> findByCategoryIdOrderByPriorityAsc(UUID categoryId);
    Optional<SlaPolicy> findByCategoryIdAndPriority(UUID categoryId, PriorityLevel priority);
}
