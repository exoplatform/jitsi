package org.exoplatform.webconferencing.jitsi.rest;

import static org.exoplatform.webconferencing.Utils.getCurrentContext;
import static org.exoplatform.webconferencing.Utils.getResourceMessages;

import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import javax.annotation.security.RolesAllowed;
import javax.jcr.RepositoryException;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import javax.ws.rs.Consumes;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.CacheControl;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.Response.Status;
import javax.ws.rs.core.UriInfo;

import org.exoplatform.webconferencing.CallInfo;
import org.exoplatform.webconferencing.CallProvider;
import org.exoplatform.webconferencing.client.ErrorInfo;
import org.gatein.portal.controller.resource.ResourceRequestHandler;
import org.json.JSONObject;

import org.exoplatform.commons.api.settings.SettingService;
import org.exoplatform.services.jcr.RepositoryService;
import org.exoplatform.services.jcr.ext.app.SessionProviderService;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.services.organization.OrganizationService;
import org.exoplatform.services.organization.UserStatus;
import org.exoplatform.services.rest.resource.ResourceContainer;
import org.exoplatform.services.security.ConversationState;
import org.exoplatform.services.security.IdentityConstants;
import org.exoplatform.webconferencing.ContextInfo;
import org.exoplatform.webconferencing.IdentityStateException;
import org.exoplatform.webconferencing.UploadFileException;
import org.exoplatform.webconferencing.UploadFileInfo;
import org.exoplatform.webconferencing.UserInfo;
import org.exoplatform.webconferencing.WebConferencingService;
import org.exoplatform.webconferencing.jitsi.JitsiProvider;
import org.exoplatform.webconferencing.jitsi.storage.RecordingOwnerStorage;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

/**
 * The Class JitsiContextResource.
 */
@Path("/jitsi")
public class JitsiContextResource implements ResourceContainer {

  /** The Constant INTERNAL_AUTH. */
  private static final String          INTERNAL_AUTH     = "internal_auth";

  /** The header the service token travels in. */
  private static final String          AUTH_TOKEN_HEADER = "X-Exoplatform-Auth";

  /** The claim that tells what a service token is for. */
  private static final String          SCOPE_CLAIM       = "scope";

  /** The scope of a token a caller with no signed-in user got with an invitation. */
  private static final String          GUEST_SCOPE       = "guest";

  /** The claim that holds the id of the guest a guest token was issued for. */
  private static final String          GUEST_ID_CLAIM    = "gid";

  /** The action of a token that opens one call on the Jitsi server. */
  private static final String          CALL_ACCESS       = "call_access";

  /** The action of a token that tells who a recording of one call belongs to. */
  private static final String          CALL_RECORDING    = "call_recording";

  /** The claim that tells what a token signed for the Jitsi server is for. */
  private static final String          ACTION_CLAIM      = "action";

  /** The action of the token of an upload link, which holds the call id only. */
  private static final String          RECORDING_UPLOAD  = "recording_upload";

  /** What the name a guest gave is followed by in a call. */
  private static final String          GUEST_NAME_SUFFIX = " (guest)";

  /** The prefix of the id the call page gives a guest. */
  private static final String          GUEST_ID_PREFIX   = "guest-";

  /** The most characters of a call participant id, as web conferencing stores it. */
  private static final int             GUEST_ID_MAX_LENGTH    = 255;

  /** The characters a guest id gets when its token is issued: a dash and a UUID. */
  private static final int             GUEST_ID_SUFFIX_LENGTH = 37;

  /** The Constant LOG. */
  private static final Log             LOG               = ExoLogger.getLogger(JitsiContextResource.class);

  /** The Constant webconferencing. */
  private final WebConferencingService webconferencing;

  /** The provider. */
  private final JitsiProvider          provider;

  /** The organization service. */
  private final OrganizationService    organization;

  /** Who the recordings of the calls belong to. */
  private final RecordingOwnerStorage  recordingOwners;

  /**
   * Instantiates a new jitsi context resource.
   *
   * @param webconferencing the webconferencing
   * @param repositoryService the repository service
   * @param sessionProviders the session providers
   * @param organization the organization service
   * @param settingService the settings service, where who the recordings belong
   *          to is kept
   */
  public JitsiContextResource(WebConferencingService webconferencing,
                              RepositoryService repositoryService,
                              SessionProviderService sessionProviders,
                              OrganizationService organization,
                              SettingService settingService) {
    this.webconferencing = webconferencing;
    this.organization = organization;
    this.recordingOwners = new RecordingOwnerStorage(settingService);
    this.provider = (JitsiProvider) webconferencing.getProvider(JitsiProvider.TYPE);
  }

  /**
   * Content.
   *
   * @param request the request
   * @param userId the user id
   * @return the response
   */
  @GET
  @Path("/context/{userId}")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      summary = "Read the call context",
      method = "GET",
      description = "Use this method to read the call context of the signed-in user, or, when no user is signed in, of the guest the service token of the request was issued for. The response is private and not cached.")
  @ApiResponses(value = { @ApiResponse(responseCode = "200", description = "Request fulfilled. Context object returned."),
      @ApiResponse(responseCode = "403", description = "The context is not available to the current request. Error code: " + ErrorInfo.CODE_ACCESS_ERROR)})
  public Response context(@Context HttpServletRequest request, @PathParam("userId") String userId) {
    if (!isContextAllowed(request, userId)) {
      return accessDenied();
    }
    ContextInfo context = getCurrentContext(userId, request.getLocale());
    return Response.ok(context, MediaType.APPLICATION_JSON).cacheControl(noStore()).build();
  }

  /**
   * Settings.
   *
   * @param request the request
   * @return the response
   */
  @GET
  @Path("/settings")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      summary = "Read the call settings",
      method = "GET",
      description = "Use this method to read the settings of the Jitsi connector as the signed-in user, or, when no user is signed in, as a guest whose service token was issued for an invitation. The response is private and not cached.")
  @ApiResponses(value = { @ApiResponse(responseCode = "200", description = "Request fulfilled. Settings object returned."),
      @ApiResponse(responseCode = "403", description = "The settings are not available to the current request. Error code: " + ErrorInfo.CODE_ACCESS_ERROR)})
  public Response settings(@Context HttpServletRequest request) {
    if (currentUserId() == null && guestClaims(request) == null) {
      return accessDenied();
    }
    if (provider != null) {
      return Response.status(Status.OK)
                     .entity(provider.getSettings())
                     .type(MediaType.APPLICATION_JSON)
                     .cacheControl(noStore())
                     .build();
    }
    return Response.status(Status.INTERNAL_SERVER_ERROR)
                   .entity("{\"error\":\"Jitsi Provider is not registered in webconferencing \"}")
                   .type(MediaType.APPLICATION_JSON)
                   .cacheControl(noStore())
                   .build();
  }

  /**
   * Saves the recording of a call in the platform. The token of the upload link
   * is signed with the external secret. One that has the action
   * {@code recording_upload} holds the call id only: who the recording belongs
   * to is read from what the platform kept when a member of the call became its
   * moderator ({@link #saveRecordingOwner(String)}). One with no action holds
   * who the recording belongs to itself, as a call app that keeps it signs it.
   *
   * @param request the request, which holds the recording
   * @param token the token
   * @return the response
   */
  @POST
  @Path("/upload")
  @Consumes(MediaType.MULTIPART_FORM_DATA)
  public Response upload(@Context HttpServletRequest request, @QueryParam("token") String token) {
    Object action = null;
    String callId = null;
    String owner = null;
    String type = null;
    String moderator = null;
    List<String> participants = null;
    try {
      Claims body = Jwts.parser()
                        .setSigningKey(Keys.hmacShaKeyFor(provider.getExternalAuthSecret().getBytes()))
                        .build()
                        .parseClaimsJws(token)
                        .getBody();
      action = body.get(ACTION_CLAIM);
      if (action != null && !RECORDING_UPLOAD.equals(action)) {
        // Signed with the same secret for another use, such as a call token
        throw new IllegalArgumentException("The token is not one of an upload link");
      }
      callId = body.get("callId", String.class);
      if (action == null) {
        owner = body.get("owner", String.class);
        type = body.get("type", String.class);
        moderator = body.get("moderator", String.class);
        participants = (List<String>) body.get("participants", List.class);
      }
    } catch (Exception e) {
      LOG.error("Cannot parse JWT token for uploading recording: {}", e.getMessage());
      return Response.status(Status.BAD_REQUEST).entity("{\"error\":\"JWT token is invalid\"}").build();
    }
    if (action != null) {
      return uploadKept(request, callId);
    }
    if (callId == null || owner == null || type == null || moderator == null) {
      return Response.status(Status.BAD_REQUEST)
                     .entity("{\"error\":\"JWT token should contain owner, type, moderator\"}")
                     .build();
    }
    return saveRecording(request, new UploadFileInfo(callId, owner, type, moderator, participants));
  }

  /**
   * Returns userinfo and auth token for user.
   *
   * @param request the request
   * @return the response
   */
  @GET
  @Path("/userinfo")
  @Produces(MediaType.APPLICATION_JSON)
  public Response userInfo(@Context HttpServletRequest request) {
    ConversationState state = ConversationState.getCurrent();
    if (state != null && !state.getIdentity().getUserId().equals(IdentityConstants.ANONIM)) {
      String userId = state.getIdentity().getUserId();
      try {
        UserInfo userInfo = webconferencing.getUserInfo(userId);
        String authToken = String.valueOf(request.getAttribute("token"));
        return Response.ok().entity(new UserInfoResponse(userInfo, authToken)).build();
      } catch (IdentityStateException e) {
        LOG.warn("Cannot find identity with id: {}", userId);
        return Response.status(Status.INTERNAL_SERVER_ERROR)
                       .entity("{\"error\":\"Cannot find identity with id: " + userId + "\"}")
                       .type(MediaType.APPLICATION_JSON)
                       .build();
      }
    }
    return Response.status(Status.UNAUTHORIZED)
                   .entity("{\"error\":\"Current user is not authorized\"}")
                   .type(MediaType.APPLICATION_JSON)
                   .build();

  }
  @GET
  @RolesAllowed("users")
  @Path("/connectorsettings")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      summary = "Read Jisti connector settings",
      method = "GET",
      description = "Use this method to read Jisti connecotr settings. This operation only available to Administrator user.")
  @ApiResponses(value = { @ApiResponse(responseCode = "200", description = "Request fulfilled. Settings object returned."),
      @ApiResponse(responseCode = "401", description = "Unauthorized user (conversation state not present). Error code: " + ErrorInfo.CODE_ACCESS_ERROR),
      @ApiResponse(responseCode = "404", description = "Provider (Jisti) not found. Error code: " + ErrorInfo.CODE_NOT_FOUND_ERROR),
      @ApiResponse(responseCode = "500", description = "Internal server error due to data encoding or formatting result to JSON. Error code: " + ErrorInfo.CODE_SERVER_ERROR)})
  public Response getConnectorSettings(@Context UriInfo uriInfo, @Context HttpServletRequest request) {
    ConversationState convo = ConversationState.getCurrent();
    if (convo != null) {
      String currentUserName = convo.getIdentity().getUserId();
      try {
        JitsiProvider jitsi = (JitsiProvider) webconferencing.getProvider(JitsiProvider.TYPE);
        if (jitsi != null) {
          CallProvider.Settings settings = jitsi.getSettings();
          settings.addMessages(getResourceMessages("locale.jitsi.Jitsi", request.getLocale()));
          return Response.ok().entity(settings).build();
        } else {
          return Response.status(Status.NOT_FOUND)
                         .entity(ErrorInfo.notFoundError("WebRTC provider not found"))
                         .build();
        }
      } catch (Throwable e) {
        LOG.error("Error getting WebRTC settings by '" + currentUserName + "'", e);
        return Response.serverError()
                       .entity(ErrorInfo.serverError("Error getting WebRTC settings"))
                       .build();
      }
    } else {
      return Response.status(Status.UNAUTHORIZED)
                     .entity(ErrorInfo.accessError("Unauthorized user"))
                     .build();
    }
  }

  /**
   * Returns the internal auth token: as is to a signed-in user, and to a
   * request with no signed-in user only when it presents the invitation of a
   * call and the id of a guest no call holds yet, as a token that opens the
   * call context and the settings only, for a guest id this method makes from
   * the id the caller gave and a random UUID ({@link #issueGuestId(String)}).
   * The response carries that id next to the token, and the caller takes it as
   * its guest id. A caller never gets a token for an id it chose itself.
   *
   * @param request the request
   * @param callId the id of the call the caller is invited to
   * @param inviteId the id of the invitation to that call
   * @param guestId the id the caller asks to take as a guest, the base of the
   *          id the token is issued for
   * @return the response
   */
  @GET
  @Path("/token")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      summary = "Read the internal auth token",
      method = "GET",
      description = "Use this method to read a service token valid 10 minutes. A request with no signed-in user gets it only for a call and an invitation it holds, and for a guest id no call holds yet: the token is issued for that id followed by a dash and a random UUID, the id cut first when the whole would exceed 255 characters, and that id is returned as guestId next to the token. The response is private and not cached.")
  @ApiResponses(value = { @ApiResponse(responseCode = "200", description = "Request fulfilled. Token object returned."),
      @ApiResponse(responseCode = "403", description = "A token is not available to the current request. Error code: " + ErrorInfo.CODE_ACCESS_ERROR),
      @ApiResponse(responseCode = "500", description = "The invitation or the guest id could not be checked. Error code: " + ErrorInfo.CODE_SERVER_ERROR)})
  public Response token(@Context HttpServletRequest request,
                        @QueryParam("callId") String callId,
                        @QueryParam("inviteId") String inviteId,
                        @QueryParam("guestId") String guestId) {
    boolean guest = currentUserId() == null;
    if (guest) {
      if (isBlank(callId) || isBlank(inviteId) || isBlank(guestId)) {
        return accessDenied();
      }
      try {
        if (!webconferencing.checkInvite(callId, inviteId, IdentityConstants.ANONIM) || !isUnusedGuestId(guestId)) {
          return accessDenied();
        }
      } catch (Exception e) {
        LOG.warn("Cannot check the invitation to call {} or the guest id {}", callId, guestId, e);
        return Response.serverError()
                       .entity(ErrorInfo.serverError("Error checking the invitation and the guest id"))
                       .type(MediaType.APPLICATION_JSON)
                       .cacheControl(noStore())
                       .build();
      }
    }
    JwtBuilder token = Jwts.builder()
                           .setSubject("exo-webconf")
                           .claim("action", INTERNAL_AUTH.toString().toLowerCase())
                           .setExpiration(new Date(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10)));
    String issuedGuestId = guest ? issueGuestId(guestId) : null;
    if (guest) {
      token.claim(SCOPE_CLAIM, GUEST_SCOPE).claim(GUEST_ID_CLAIM, issuedGuestId);
    }
    String jwt = token.signWith(Keys.hmacShaKeyFor(provider.getInternalAuthSecret().getBytes())).compact();
    String entity = "{\"token\": \" " + jwt + "\""
        + (guest ? ", \"guestId\": " + JSONObject.quote(issuedGuestId) : "") + "}";
    return Response.ok().entity(entity).cacheControl(noStore()).build();
  }

  /**
   * Returns the token that opens one call on the Jitsi server: to a signed-in
   * user who is on the call, or to the guest the service token of the request
   * was issued for, once the call holds that guest. The token names the caller.
   * A signed-in user who is on the call as more than a guest gets next to it a
   * second token, which tells who a recording of the call belongs to: the owner
   * and the participants read from the call, and as moderator the user who asks
   * for the token. A call app that keeps who the recording belongs to keeps the
   * last one it is given; a call app that leaves it to the platform does not
   * need it ({@link #saveRecordingOwner(String)}). The token holds every
   * participant of the call, so it is sent in a request body: a large space's
   * would not fit in a header. A guest, a platform user the call's invitation
   * added included, records no call and gets the first token only.
   *
   * @param request the request
   * @param callId the id of the call
   * @param guestName the name a guest gave, not read for a signed-in user
   * @return the response
   */
  @GET
  @Path("/calltoken")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      summary = "Read the token of a call",
      method = "GET",
      description = "Use this method to read the token, valid 10 minutes, that opens one call on the Jitsi server. A signed-in user gets it for a call they are on; a request with no signed-in user gets it with the service token of a guest the call holds. The response is private and not cached.")
  @ApiResponses(value = { @ApiResponse(responseCode = "200", description = "Request fulfilled. Token object returned."),
      @ApiResponse(responseCode = "403", description = "The call does not exist, its id is not in lower case or the caller is not on it. Error code: " + ErrorInfo.CODE_ACCESS_ERROR),
      @ApiResponse(responseCode = "500", description = "The call could not be read. Error code: " + ErrorInfo.CODE_SERVER_ERROR)})
  public Response callToken(@Context HttpServletRequest request,
                            @QueryParam("callId") String callId,
                            @QueryParam("guestName") String guestName) {
    String userId = currentUserId();
    boolean guest = userId == null;
    if (guest) {
      Claims claims = guestClaims(request);
      userId = claims == null ? null : claims.get(GUEST_ID_CLAIM, String.class);
    }
    if (isBlank(userId) || isBlank(callId)) {
      return accessDenied();
    }
    // Jitsi compares the names of the rooms in lower case. The Jitsi connector
    // creates its calls under slugified ids, which are in lower case
    if (!callId.equals(callId.toLowerCase(Locale.ROOT))) {
      return accessDenied();
    }
    try {
      CallInfo call = webconferencing.getCall(callId);
      // One answer for a call that does not exist and a call the caller is not
      // on, the 403 the other endpoints of this resource give
      if (call == null || call.getOwner() == null || !webconferencing.isOnCall(call, userId)) {
        return accessDenied();
      }
      String name = guest ? guestDisplayName(guestName) : displayName(userId);
      JSONObject entity = new JSONObject().put("token", callJwt(CALL_ACCESS, callId, Map.of("name", name)));
      if (!guest && webconferencing.isOnCallAsMember(call, userId)) {
        entity.put("recordingToken",
                   callJwt(CALL_RECORDING,
                           callId,
                           Map.of("owner",
                                  call.getOwner().getId(),
                                  "type",
                                  call.getOwner().getType(),
                                  "moderator",
                                  userId,
                                  "participants",
                                  participantIds(call))));
      }
      return Response.ok()
                     .entity(entity.toString())
                     .type(MediaType.APPLICATION_JSON)
                     .cacheControl(noStore())
                     .build();
    } catch (Exception e) {
      LOG.warn("Cannot issue the token of call {}", callId, e);
      return Response.serverError()
                     .entity(ErrorInfo.serverError("Error reading the call"))
                     .type(MediaType.APPLICATION_JSON)
                     .cacheControl(noStore())
                     .build();
    }
  }

  /**
   * Keeps who a recording of one call belongs to, so that the upload of the
   * recording reads it: the owner, its type and the participants of the stored
   * call, and as moderator the signed-in user. The request holds the call id
   * only. The call app asks for it when a member of the call becomes the
   * moderator of its room; the last one to ask is the moderator that is kept. It
   * is kept apart from the call, a one-to-one call being removed from the
   * platform when it ends: it can be read for
   * {@link RecordingOwnerStorage#LIFETIME} after it is last saved, and is
   * removed by a later save.
   *
   * @param callId the id of the call
   * @return 204 once kept; 400 for a call id that is blank or not in lower case;
   *         401 when no user is signed in; 403 for a user who is on the call as a
   *         guest only; 404 when the call does not exist, has no owner, or the
   *         user is not on it; 500 when the call can't be read or the data kept
   */
  @POST
  @Path("/recordingowner")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      summary = "Keep who a recording of a call belongs to",
      method = "POST",
      description = "Use this method to keep who a recording of a call belongs to, when the signed-in user becomes the moderator of the call. The owner and the participants are read from the call, and the signed-in user is its moderator. What is kept can be read for 24 hours after it is last saved, and is removed by a later save. The response is private and not cached.")
  @ApiResponses(value = { @ApiResponse(responseCode = "204", description = "Request fulfilled."),
      @ApiResponse(responseCode = "400", description = "The call id is blank or not in lower case. Error code: " + ErrorInfo.CODE_CLIENT_ERROR),
      @ApiResponse(responseCode = "401", description = "No user is signed in. Error code: " + ErrorInfo.CODE_ACCESS_ERROR),
      @ApiResponse(responseCode = "403", description = "The user is on the call as a guest only. Error code: " + ErrorInfo.CODE_ACCESS_ERROR),
      @ApiResponse(responseCode = "404", description = "The call does not exist or the user is not on it. Error code: " + ErrorInfo.CODE_NOT_FOUND_ERROR),
      @ApiResponse(responseCode = "500", description = "The call could not be read or the data kept. Error code: " + ErrorInfo.CODE_SERVER_ERROR)})
  public Response saveRecordingOwner(@QueryParam("callId") String callId) {
    String userId = currentUserId();
    if (userId == null) {
      return refused(Status.UNAUTHORIZED, ErrorInfo.accessError("Unauthorized user"));
    }
    if (isBlank(callId) || !callId.equals(callId.toLowerCase(Locale.ROOT))) {
      return refused(Status.BAD_REQUEST, ErrorInfo.clientError("The call id is blank or not in lower case"));
    }
    try {
      CallInfo call = webconferencing.getCall(callId);
      if (call == null || call.getOwner() == null) {
        return refused(Status.NOT_FOUND, ErrorInfo.notFoundError("Call not found"));
      }
      if (!webconferencing.isOnCallAsMember(call, userId)) {
        return webconferencing.isOnCall(call, userId) ? accessDenied()
                                                      : refused(Status.NOT_FOUND, ErrorInfo.notFoundError("Call not found"));
      }
      recordingOwners.save(new UploadFileInfo(callId,
                                              call.getOwner().getId(),
                                              call.getOwner().getType(),
                                              userId,
                                              participantIds(call)));
      return Response.noContent().cacheControl(noStore()).build();
    } catch (Exception e) {
      LOG.warn("Cannot keep who a recording of call {} belongs to", callId, e);
      return Response.serverError()
                     .entity(ErrorInfo.serverError("Error keeping the owner of the recording"))
                     .type(MediaType.APPLICATION_JSON)
                     .cacheControl(noStore())
                     .build();
    }
  }

  /**
   * Content.
   *
   * @return the response
   */
  @GET
  @Path("/resources/version")
  public Response resourcesVersion() {
    return Response.status(Status.OK).entity(ResourceRequestHandler.VERSION).build();
  }

  private Response uploadKept(HttpServletRequest request, String callId) {
    UploadFileInfo uploadFileInfo;
    try {
      uploadFileInfo = callId == null ? null : recordingOwners.find(callId);
    } catch (Exception e) {
      LOG.error("Cannot read who the recording of call " + callId + " belongs to", e);
      return Response.serverError().entity("{\"error\":\"Cannot read the owner of the recording\"}").build();
    }
    if (uploadFileInfo == null) {
      LOG.warn("Nothing is kept of who the recording of call {} belongs to: the recording is not saved", callId);
      return Response.status(Status.BAD_REQUEST)
                     .entity("{\"error\":\"No owner is kept for the recording of this call\"}")
                     .build();
    }
    return saveRecording(request, uploadFileInfo);
  }

  private Response saveRecording(HttpServletRequest request, UploadFileInfo uploadFileInfo) {
    String owner = uploadFileInfo.getIdentity();
    try {
      webconferencing.uploadFile(uploadFileInfo, request);
      return Response.ok().build();
    } catch (RepositoryException | UploadFileException e) {
      LOG.error("Cannot upload recording for " + owner, e);
      return Response.serverError().entity("{\"error\":\"Cannot upload recording for " + owner + "\"}").build();
    }
  }

  private static List<String> participantIds(CallInfo call) {
    return call.getParticipants().stream().map(UserInfo::getId).toList();
  }

  private static CacheControl noStore() {
    CacheControl cacheControl = new CacheControl();
    cacheControl.setPrivate(true);
    cacheControl.setNoCache(true);
    cacheControl.setNoStore(true);
    return cacheControl;
  }

  /**
   * Whether the context of the given id may be returned to the current
   * request: a signed-in user gets their own context only, and a request
   * without a signed-in user gets the context of the guest its service token
   * was issued for, as long as no call holds that guest yet, never a platform
   * user's or another guest's. The endpoint never passes a null or an empty id.
   *
   * @param request the request
   * @param userId the id the context is asked for
   * @return true when the context may be returned
   */
  boolean isContextAllowed(HttpServletRequest request, String userId) {
    String currentUserId = currentUserId();
    if (currentUserId != null) {
      return currentUserId.equals(userId);
    }
    Claims claims = guestClaims(request);
    if (claims == null || !userId.equals(claims.get(GUEST_ID_CLAIM, String.class))) {
      return false;
    }
    try {
      return isUnusedGuestId(userId);
    } catch (Exception e) {
      LOG.warn("Cannot check whether {} is a platform user or is on a call", userId, e);
      return false;
    }
  }

  /**
   * Whether an id may be taken by a guest: it starts with the prefix of a
   * guest id, no platform user holds it and no call holds it as a participant
   * yet, a guest being added to a call once it has its context.
   *
   * @param guestId the id
   * @return true when the id is one a guest may take
   * @throws Exception when the users or the calls cannot be read
   */
  private boolean isUnusedGuestId(String guestId) throws Exception {
    return guestId.startsWith(GUEST_ID_PREFIX)
        && organization.getUserHandler().findUserByName(guestId, UserStatus.ANY) == null
        && webconferencing.getUserCalls(guestId).length == 0;
  }

  /**
   * The id a guest token is issued for: the given id followed by a dash and a
   * random UUID, the given id cut first when needed so that the whole id fits
   * in a call participant id ({@value #GUEST_ID_MAX_LENGTH} characters), never
   * in the middle of a surrogate pair.
   *
   * @param guestId the id the caller asked with
   * @return the id the token is issued for
   */
  private static String issueGuestId(String guestId) {
    int end = Math.min(guestId.length(), GUEST_ID_MAX_LENGTH - GUEST_ID_SUFFIX_LENGTH);
    if (end < guestId.length() && Character.isHighSurrogate(guestId.charAt(end - 1))) {
      end--;
    }
    return guestId.substring(0, end) + "-" + UUID.randomUUID();
  }

  /**
   * Signs a token of one call for the Jitsi server, valid 10 minutes.
   */
  private String callJwt(String action, String callId, Map<String, Object> claims) {
    JwtBuilder token = Jwts.builder()
                           .setSubject("exo-webconf")
                           .claim(ACTION_CLAIM, action)
                           .claim("callId", callId)
                           .setExpiration(new Date(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10)));
    claims.forEach(token::claim);
    return token.signWith(Keys.hmacShaKeyFor(provider.getExternalAuthSecret().getBytes())).compact();
  }

  private String displayName(String userId) throws IdentityStateException {
    UserInfo user = webconferencing.getUserInfo(userId);
    return user == null ? userId : user.getFirstName() + " " + user.getLastName();
  }

  private static String guestDisplayName(String guestName) {
    return ((guestName == null ? "" : guestName.trim()) + GUEST_NAME_SUFFIX).trim();
  }

  /**
   * Gives the id of the signed-in user.
   *
   * @return the id, or null when no user is signed in
   */
  private static String currentUserId() {
    ConversationState state = ConversationState.getCurrent();
    String userId = state == null || state.getIdentity() == null ? null : state.getIdentity().getUserId();
    return userId == null || IdentityConstants.ANONIM.equals(userId) ? null : userId;
  }

  /**
   * Reads the claims of the service token the request carries when it is
   * one issued for an invitation: signed with the internal secret, not
   * expired and of the guest scope. The token the gateway signs for the
   * requests it forwards is none of these.
   *
   * @param request the request
   * @return the claims, or null when the request carries no such token
   */
  private Claims guestClaims(HttpServletRequest request) {
    String token = request.getHeader(AUTH_TOKEN_HEADER);
    if (isBlank(token) || provider == null) {
      return null;
    }
    try {
      Claims claims = Jwts.parser()
                          .setSigningKey(Keys.hmacShaKeyFor(provider.getInternalAuthSecret().getBytes()))
                          .build()
                          .parseClaimsJws(token.trim())
                          .getBody();
      return INTERNAL_AUTH.equals(claims.get("action")) && GUEST_SCOPE.equals(claims.get(SCOPE_CLAIM)) ? claims : null;
    } catch (Exception e) {
      LOG.debug("The service token of the request is not a valid guest token: {}", e.getMessage());
      return null;
    }
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }

  private static Response accessDenied() {
    return refused(Status.FORBIDDEN, ErrorInfo.accessError("Access denied"));
  }

  private static Response refused(Status status, ErrorInfo error) {
    return Response.status(status)
                   .entity(error)
                   .type(MediaType.APPLICATION_JSON)
                   .cacheControl(noStore())
                   .build();
  }

  /**
   * The Class Context.
   */
  public class InitContext {

    /** The username. */
    private final String      username;

    /** The user info. */
    private final UserInfo    userInfo;

    /** The context. */
    private final ContextInfo context;

    /**
     * Instantiates a new context.
     *
     * @param username the username
     * @param userInfo the user info
     * @param context the context
     */
    public InitContext(String username, UserInfo userInfo, ContextInfo context) {
      this.username = username;
      this.userInfo = userInfo;
      this.context = context;
    }

    /**
     * Gets the username.
     *
     * @return the username
     */
    public String getUsername() {
      return username;
    }

    /**
     * Gets the user info.
     *
     * @return the user info
     */
    public UserInfo getUserInfo() {
      return userInfo;
    }

    /**
     * Gets the context.
     *
     * @return the context
     */
    public ContextInfo getContext() {
      return context;
    }

  }

  /**
   * The Class UserInfoResponse.
   */
  public class UserInfoResponse {

    /** The user info. */
    private final UserInfo userInfo;

    /** The auth token. */
    private final String   authToken;

    /**
     * Instantiates a new user info response.
     *
     * @param userInfo the user info
     * @param authToken the auth token
     */
    public UserInfoResponse(UserInfo userInfo, String authToken) {
      this.userInfo = userInfo;
      this.authToken = authToken;
    }

    /**
     * Gets the user info.
     *
     * @return the user info
     */
    public UserInfo getUserInfo() {
      return userInfo;
    }

    /**
     * Gets the auth token.
     *
     * @return the auth token
     */
    public String getAuthToken() {
      return authToken;
    }
  }
}
