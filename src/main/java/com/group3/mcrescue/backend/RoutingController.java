package com.group3.mcrescue.backend;

import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Open-source routing endpoint backed by the local OSRM container.
 *
 * <p>Example:</p>
 * <pre>
 * GET /routes/rescue?rescuerLat=14.5991&amp;rescuerLng=120.9842
 *                    &amp;riderLat=14.6061&amp;riderLng=120.9860&amp;snap=true
 * </pre>
 */
@RestController
@CrossOrigin(originPatterns = "*")
public class RoutingController {

    private final OsrmRoutingService routing;

    public RoutingController(OsrmRoutingService routing) {
        this.routing = routing;
    }

    @GetMapping("/routes/rescue")
    public Map<String, Object> rescueRoute(
            @RequestParam("rescuerLat") double rescuerLat,
            @RequestParam("rescuerLng") double rescuerLng,
            @RequestParam("riderLat") double riderLat,
            @RequestParam("riderLng") double riderLng,
            @RequestParam(value = "snap", defaultValue = "false") boolean snap
    ) {
        return routing.route(rescuerLat, rescuerLng, riderLat, riderLng, snap).toMap();
    }
}
