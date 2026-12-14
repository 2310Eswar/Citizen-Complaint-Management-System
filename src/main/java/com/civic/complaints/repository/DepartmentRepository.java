package com.civic.complaints.repository;

import com.civic.complaints.entity.Department;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface DepartmentRepository extends JpaRepository<Department, UUID>, JpaSpecificationExecutor<Department> {

    boolean existsByNameIgnoreCase(String name);

    boolean existsByCodeIgnoreCase(String code);

    boolean existsByNameIgnoreCaseAndIdNot(String name, UUID id);

    boolean existsByCodeIgnoreCaseAndIdNot(String code, UUID id);

    @Query(value = "SELECT COUNT(*) FROM officers o JOIN users u ON o.user_id = u.id WHERE o.department_id = :deptId AND u.is_active = TRUE AND o.is_active = TRUE", nativeQuery = true)
    long countActiveOfficers(@Param("deptId") UUID deptId);

    @Query(value = "SELECT COUNT(*) FROM complaints WHERE department_id = :deptId AND status NOT IN ('CLOSED', 'REJECTED')", nativeQuery = true)
    long countOpenComplaints(@Param("deptId") UUID deptId);
}
