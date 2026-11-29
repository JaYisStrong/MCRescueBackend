package com.group3.mcrescue.backend;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * A live GPS ping from a rider's phone while waiting at the breakdown spot.
 * Broadcast on {@code /topic/rescue.{requestId}.rider} so the rescuer sees both
 * the pinned breakdown spot and the rider's live (blue) dot.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class RiderLocation {

    private String requestId = "";
    private String riderId = "";
    private double latitude;
    private double longitude;
    private double bearing;
    private double accuracy;
    private long timestamp;

    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }

    public String getRiderId() { return riderId; }
    public void setRiderId(String riderId) { this.riderId = riderId; }

    public double getLatitude() { return latitude; }
    public void setLatitude(double latitude) { this.latitude = latitude; }

    public double getLongitude() { return longitude; }
    public void setLongitude(double longitude) { this.longitude = longitude; }

    public double getBearing() { return bearing; }
    public void setBearing(double bearing) { this.bearing = bearing; }

    public double getAccuracy() { return accuracy; }
    public void setAccuracy(double accuracy) { this.accuracy = accuracy; }

    public long getTimestamp() { return timestamp; }
    public void setTimestamp(long timestamp) { this.timestamp = timestamp; }
}
