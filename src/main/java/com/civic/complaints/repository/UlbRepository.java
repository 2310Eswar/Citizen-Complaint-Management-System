package com.civic.complaints.repository;

import com.civic.complaints.entity.Ulb;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UlbRepository extends JpaRepository<Ulb, UUID> {

    Optional<Ulb> findByUlbCode(String ulbCode);

    List<Ulb> findByIsActiveTrueOrderByDistrictNameAscNameAsc();

    List<Ulb> findByIsActiveTrueAndDistrictNameIgnoreCaseOrderByNameAsc(String districtName);

    List<Ulb> findByIsActiveTrueAndNameContainingIgnoreCaseOrderByDistrictNameAscNameAsc(String name);

    List<Ulb> findByIsActiveTrueAndDistrictNameIgnoreCaseAndNameContainingIgnoreCaseOrderByNameAsc(
            String districtName,
            String name
    );

    @Query("SELECT DISTINCT u.districtName FROM Ulb u WHERE u.isActive = TRUE ORDER BY u.districtName ASC")
    List<String> findDistinctActiveDistrictNames();
}
