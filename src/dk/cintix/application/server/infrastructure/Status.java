package dk.cintix.application.server.infrastructure;

/**
 *
 * @author migo
 */
public enum Status {

    OK(200, "OK"),
    Created(201, "Created"),
    Accepted(202, "Accepted"),
    BadRequest(400, "Bad Request"),
    Unauthorized(401, "Unauthorized"),
    Forbidden(403, "Forbidden"),
    NotFound(404, "Not Found"),
    MethodNotAllowed(405, "Method Not Allowed"),
    RequestTimeout(408, "Request Timeout"),
    PayloadTooLarge(413, "Payload Too Large"),
    TooManyRequests(429, "Too Many Requests"),
    BadGateway(502, "Bad Gateway"),
    ServiceUnavailable(503, "Service Unavailable"),
    InternalServerError(500, "Internal Server Error"),
    MovedPermanently(301, "Moved Permanently"),
    MovedTemporary(302, "Temporary Redirect"),
    NoContent(204, "No Content"),
    All(-1, "Status");

    private static final Status[] STATUSES = values();

    private final int value;
    private final String reason;

    private Status(int value, String reason) {
        this.value = value;
        this.reason = reason;
    }

    public int getValue() {
        return value;
    }

    public String getReason() {
        return reason;
    }

    public static String reasonFor(int code) {
        for (Status status : STATUSES) {
            if (status.value == code) {
                return status.reason;
            }
        }
        return "Status";
    }

}
