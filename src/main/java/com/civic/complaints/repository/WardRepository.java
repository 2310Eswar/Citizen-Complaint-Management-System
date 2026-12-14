package com.civic.complaints.repository;

import com.civic.complaints.entity.Ward;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WardRepository extends JpaRepository<Ward, UUID>, JpaSpecificationExecutor<Ward> {

    boolean existsByWardNumber(Integer wardNumber);

    Optional<Ward> findByWardNumber(Integer wardNumber);

    Optional<Ward> findFirstByIsProtectedTrue();

    boolean existsByNameIgnoreCase(String name);

    boolean existsByWardNumberAndIdNot(Integer wardNumber, UUID id);

    boolean existsByNameIgnoreCaseAndIdNot(String name, UUID id);

    boolean existsByUlbIsNullAndWardNumber(Integer wardNumber);

    boolean existsByUlbIsNullAndWardNumberAndIdNot(Integer wardNumber, UUID id);

    boolean existsByUlbIsNullAndNameIgnoreCase(String name);

    boolean existsByUlbIsNullAndNameIgnoreCaseAndIdNot(String name, UUID id);

    boolean existsByUlb_IdAndWardNumberAndIdNot(UUID ulbId, Integer wardNumber, UUID id);

    boolean existsByUlb_IdAndNameIgnoreCaseAndIdNot(UUID ulbId, String name, UUID id);

    List<Ward> findByIsActiveTrueAndIsProtectedFalseOrderByWardNumberAsc();

    @Query("SELECT w FROM Ward w LEFT JOIN FETCH w.ulb WHERE w.isActive = TRUE ORDER BY w.wardNumber ASC")
    List<Ward> findByIsActiveTrueOrderByWardNumberAsc();

    @Query(value = """
            SELECT ST_IsValid(ST_GeomFromText(:wkt, 4326)) AS is_valid,
                   ST_IsValidReason(ST_GeomFromText(:wkt, 4326)) AS reason,
                   ST_IsEmpty(ST_GeomFromText(:wkt, 4326)) AS is_empty,
                   ROUND((ST_Area(ST_GeomFromText(:wkt, 4326)::geography) / 1000000.0)::numeric, 4) AS area_sq_km
            """, nativeQuery = true)
    List<Object[]> validateGeometryWkt(@Param("wkt") String wkt);

    @Query(value = """
            SELECT w.name
            FROM wards w
            WHERE w.is_active = TRUE
              AND w.is_protected = FALSE
              AND (:excludeWardId IS NULL OR w.id <> CAST(:excludeWardId AS uuid))
              AND ST_Intersects(w.boundary, ST_GeomFromText(:wkt, 4326))
              AND ST_Area(ST_Intersection(w.boundary, ST_GeomFromText(:wkt, 4326))::geography) > :toleranceSqMeters
            ORDER BY w.ward_number
            """, nativeQuery = true)
    List<String> findOverlappingActiveWardNames(@Param("wkt") String wkt,
                                                @Param("excludeWardId") UUID excludeWardId,
                                                @Param("toleranceSqMeters") double toleranceSqMeters);

    @Query(value = """
            SELECT w.*
            FROM wards w
            WHERE w.is_active = TRUE
              AND w.is_protected = FALSE
              AND w.boundary IS NOT NULL
              AND (
                  w.min_lat IS NULL
                  OR (w.min_lat <= :lat AND w.max_lat >= :lat AND w.min_lng <= :lng AND w.max_lng >= :lng)
              )
              AND ST_Covers(w.boundary, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326))
            ORDER BY (w.ulb_id IS NULL) ASC, w.ward_number ASC
            LIMIT 1
            """, nativeQuery = true)
    Optional<Ward> findActiveWardByPoint(@Param("lng") double lng, @Param("lat") double lat);

    @Query(value = """
            SELECT CAST(w.id AS text) AS id,
                   ST_AsGeoJSON(
                       COALESCE(
                           NULLIF(
                               ST_Multi(ST_CollectionExtract(ST_MakeValid(ST_SimplifyPreserveTopology(w.boundary, :tolerance)), 3)),
                               ST_GeomFromText('MULTIPOLYGON EMPTY', 4326)
                           ),
                           w.boundary
                       )
                   ) AS geojson
            FROM wards w
            WHERE w.id IN (:wardIds)
              AND w.boundary IS NOT NULL
            """, nativeQuery = true)
    List<Object[]> findSimplifiedGeoJsonByIds(@Param("wardIds") Collection<UUID> wardIds,
                                              @Param("tolerance") double tolerance);

    @Query("SELECT w FROM Ward w LEFT JOIN FETCH w.ulb WHERE w.id = :id")
    Optional<Ward> findByIdWithUlb(@Param("id") UUID id);

    @Query(value = """
            SELECT jsonb_build_object(
                'type', 'FeatureCollection',
                'features', COALESCE(jsonb_agg(
                    jsonb_build_object(
                        'type', 'Feature',
                        'id', CAST(w.id AS text),
                        'properties', jsonb_build_object(
                            'id', CAST(w.id AS text),
                            'wardNumber', w.ward_number,
                            'wardCode', w.ward_code,
                            'name', w.name,
                            'ulbId', CAST(u.id AS text),
                            'ulbCode', u.ulb_code,
                            'ulbName', u.name,
                            'districtName', u.district_name,
                            'areaSqKm', w.area_sq_km
                        ),
                        'geometry', ST_AsGeoJSON(
                            COALESCE(
                                NULLIF(
                                    ST_Multi(ST_CollectionExtract(ST_MakeValid(ST_SimplifyPreserveTopology(w.boundary, :tolerance)), 3)),
                                    ST_GeomFromText('MULTIPOLYGON EMPTY', 4326)
                                ),
                                w.boundary
                            )
                        )::jsonb
                    )
                    ORDER BY (w.ulb_id IS NULL) ASC, w.ward_number ASC
                ), '[]'::jsonb)
            )::text
            FROM wards w
            LEFT JOIN ulbs u ON u.id = w.ulb_id
            WHERE w.is_active = TRUE
              AND w.is_protected = FALSE
              AND w.boundary IS NOT NULL
              AND (:ulbIdText = '' OR w.ulb_id = CAST(:ulbIdText AS uuid))
              AND (:ulbCode = '' OR u.ulb_code = :ulbCode)
              AND (:district = '' OR LOWER(u.district_name) = LOWER(:district))
            """, nativeQuery = true)
    String findSimplifiedFeatureCollectionGeoJson(
            @Param("ulbIdText") String ulbIdText,
            @Param("ulbCode") String ulbCode,
            @Param("district") String district,
            @Param("tolerance") double tolerance);

    @Query(value = "SELECT COUNT(*) FROM officers o JOIN users u ON o.user_id = u.id WHERE o.ward_id = :wardId AND u.is_active = TRUE", nativeQuery = true)
    long countActiveOfficers(@Param("wardId") UUID wardId);

    @Query(value = "SELECT COUNT(*) FROM officers WHERE ward_id = :wardId", nativeQuery = true)
    long countAllOfficers(@Param("wardId") UUID wardId);

    @Query(value = "SELECT COUNT(*) FROM complaints WHERE ward_id = :wardId AND status NOT IN ('CLOSED', 'REJECTED')", nativeQuery = true)
    long countOpenComplaints(@Param("wardId") UUID wardId);

    @Query(value = "SELECT COUNT(*) FROM complaints WHERE ward_id = :wardId", nativeQuery = true)
    long countAllComplaints(@Param("wardId") UUID wardId);
}
