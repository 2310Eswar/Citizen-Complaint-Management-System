package com.civic.complaints.service.admin;

import com.civic.complaints.dto.admin.WardDtos.GeoJsonMultiPolygonDto;
import com.civic.complaints.exception.BusinessException;
import org.locationtech.jts.geom.*;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class WardGeoJsonMapper {

    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory(new PrecisionModel(), 4326);

    public MultiPolygon toMultiPolygon(GeoJsonMultiPolygonDto dto) {
        if (dto == null) {
            throw new BusinessException("Ward boundary GeoJSON is required");
        }
        if (!"MultiPolygon".equals(dto.getType())) {
            throw new BusinessException("Ward boundary GeoJSON type must be 'MultiPolygon'");
        }
        if (dto.getSrid() != null && dto.getSrid() != 4326) {
            throw new BusinessException("Ward boundary SRID must be 4326 (WGS84)");
        }
        if (dto.getCoordinates() == null || dto.getCoordinates().isEmpty()) {
            throw new BusinessException("Ward boundary coordinates must not be empty");
        }

        List<Polygon> polygons = new ArrayList<>();
        for (List<List<List<Double>>> polyCoords : dto.getCoordinates()) {
            if (polyCoords == null || polyCoords.isEmpty()) {
                throw new BusinessException("Polygon inside MultiPolygon cannot be empty");
            }
            LinearRing shell = toLinearRing(polyCoords.get(0));
            LinearRing[] holes = new LinearRing[polyCoords.size() - 1];
            for (int i = 1; i < polyCoords.size(); i++) {
                holes[i - 1] = toLinearRing(polyCoords.get(i));
            }
            polygons.add(GEOMETRY_FACTORY.createPolygon(shell, holes));
        }

        MultiPolygon multi = GEOMETRY_FACTORY.createMultiPolygon(polygons.toArray(new Polygon[0]));
        multi.setSRID(4326);
        return multi;
    }

    public GeoJsonMultiPolygonDto toDto(MultiPolygon multi) {
        if (multi == null) {
            return null;
        }
        List<List<List<List<Double>>>> polygons = new ArrayList<>();
        for (int p = 0; p < multi.getNumGeometries(); p++) {
            Polygon poly = (Polygon) multi.getGeometryN(p);
            List<List<List<Double>>> rings = new ArrayList<>();
            rings.add(toRingCoords(poly.getExteriorRing()));
            for (int h = 0; h < poly.getNumInteriorRing(); h++) {
                rings.add(toRingCoords(poly.getInteriorRingN(h)));
            }
            polygons.add(rings);
        }
        return GeoJsonMultiPolygonDto.builder()
                .type("MultiPolygon")
                .srid(4326)
                .coordinates(polygons)
                .build();
    }

    private LinearRing toLinearRing(List<List<Double>> ringCoords) {
        if (ringCoords == null || ringCoords.size() < 4) {
            throw new BusinessException("Each polygon ring must have at least 4 coordinate pairs");
        }
        Coordinate[] coords = new Coordinate[ringCoords.size()];
        for (int i = 0; i < ringCoords.size(); i++) {
            List<Double> pt = ringCoords.get(i);
            if (pt == null || pt.size() < 2 || pt.get(0) == null || pt.get(1) == null) {
                throw new BusinessException("Each coordinate must contain [longitude, latitude]");
            }
            double lon = pt.get(0);
            double lat = pt.get(1);
            if (!Double.isFinite(lon) || !Double.isFinite(lat) || lon < -180.0 || lon > 180.0 || lat < -90.0 || lat > 90.0) {
                throw new BusinessException("Coordinates out of WGS84 bounds [-180..180, -90..90]");
            }
            coords[i] = new Coordinate(lon, lat);
        }
        if (!coords[0].equals2D(coords[coords.length - 1])) {
            throw new BusinessException("Polygon ring must be closed (first coordinate must equal last coordinate)");
        }
        return GEOMETRY_FACTORY.createLinearRing(coords);
    }

    private List<List<Double>> toRingCoords(LineString ring) {
        List<List<Double>> out = new ArrayList<>();
        for (Coordinate c : ring.getCoordinates()) {
            out.add(List.of(c.x, c.y));
        }
        return out;
    }
}
