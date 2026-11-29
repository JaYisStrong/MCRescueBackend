package com.group3.mcrescue.backend;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * A single live GPS ping coming from a rescuer device.
 *
 * <p>Kept as a mutable POJO (instead of a record) so Jackson can bind partial
 * payloads coming from older app builds without failing.</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class TrackedLocation {

    private String requestId = "";
    private String rescuerId = "";
    private double latitude;
    private double longitude;
    private double bearing;
    private double speed;
    private long timestamp;
    private double distanceKm;
    private int etaMinutes;

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public String getRescuerId() {
        return rescuerId;
    }

    public void setRescuerId(String rescuerId) {
        this.rescuerId = rescuerId;
    }

    public double getLatitude() {
        return latitude;
    }

    public void setLatitude(double latitude) {
        this.latitude = latitude;
    }

    public double getLongitude() {
        return longitude;
    }

    public void setLongitude(double longitude) {
        this.longitude = longitude;
    }

    public double getBearing() {
        return bearing;
    }

    public void setBearing(double bearing) {
        this.bearing = bearing;
    }

    public double getSpeed() {
        return speed;
    }

    public void setSpeed(double speed) {
        this.speed = speed;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    public double getDistanceKm() {
        return distanceKm;
    }

    public void setDistanceKm(double distanceKm) {
        this.distanceKm = distanceKm;
    }

    public int getEtaMinutes() {
        return etaMinutes;
    }

    public void setEtaMinutes(int etaMinutes) {
        this.etaMinutes = etaMinutes;
    }
}
