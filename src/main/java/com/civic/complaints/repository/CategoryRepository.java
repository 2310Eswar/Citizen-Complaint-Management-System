package com.civic.complaints.repository;

import com.civic.complaints.entity.Category;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface CategoryRepository extends JpaRepository<Category, UUID>, JpaSpecificationExecutor<Category> {

    boolean existsByDepartmentIdAndNameIgnoreCase(UUID departmentId, String name);

    boolean existsByDepartmentIdAndNameIgnoreCaseAndIdNot(UUID departmentId, String name, UUID id);

    List<Category> findByIsActiveTrueOrderByNameAsc();

    List<Category> findByIsActiveTrueAndDepartmentIdOrderByNameAsc(UUID departmentId);

    @Query(value = "SELECT COUNT(*) FROM complaints WHERE category_id = :categoryId AND status NOT IN ('CLOSED', 'REJECTED')", nativeQuery = true)
    long countOpenComplaints(@Param("categoryId") UUID categoryId);
}
