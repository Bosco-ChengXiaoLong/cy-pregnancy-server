package com.chunyu.pregnancy.health.validate;

import com.chunyu.pregnancy.common.exception.BizException;
import com.chunyu.pregnancy.health.dto.CloudDtos;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** 冻结 DTO 的运行时白名单校验。不重算医学值，只拒绝未知字段和非法结构。 */
public final class RecordValidator {
  private static final Pattern UUID_PATTERN =
      Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");
  private static final Pattern DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
  private static final Pattern TIME_PATTERN = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");
  private static final Pattern ID_PATTERN = Pattern.compile("^[A-Za-z0-9:_.-]{1,128}$");
  private static final Pattern SAFE_TEXT = Pattern.compile("^[A-Za-z0-9:_./+ ()+-]{1,128}$");
  private static final Set<String> METHODS = set("LMP", "EDD", "IVF", "CRL", "KNOWN_GA");
  private static final Set<String> BASIS_INPUT_METHODS = set("LMP", "EDD", "IVF", "CRL", "KNOWN_GA");
  private static final Set<String> STANDARDS = set("INTERGROWTH", "CUHK");
  private static final Set<String> FETUSES = set("singleton", "A", "B", "A+B", "unknown");
  private static final Set<String> MEASUREMENTS = set("CRL", "BPD", "HC", "AC", "FL");
  private static final Set<String> RAW_METRICS = set("CRL", "BPD", "HC", "AC", "FL", "EFW");
  private static final Set<String> OBS_RAW_KEYS =
      set(
          "value", "unit", "numerator", "denominator", "method", "samePhase", "gestationalAgeDays",
          "gaDays", "lmp", "edd", "crl", "bpd", "hc", "ac", "fl", "hcAcRatio", "flAcRatio");
  private static final Set<String> OBS_NORMALIZED_KEYS =
      set(
          "value", "ratio", "normalized", "bpd", "hc", "ac", "fl", "crl", "hcAcRatio", "flAcRatio",
          "gestationalAgeDays");
  private static final Set<String> APPOINTMENT_STATUSES =
      set("planned", "booked", "completed", "skipped");
  private static final String POLICY_VERSION = "health-records-v1";

  private RecordValidator() {}

  private static Set<String> set(String... values) {
    HashSet<String> result = new HashSet<String>();
    Collections.addAll(result, values);
    return result;
  }

  private static BizException invalid() {
    return new BizException(422, "VALIDATION_FAILED", "请求字段缺失或格式无效");
  }

  private static void check(boolean condition) {
    if (!condition) {
      throw invalid();
    }
  }

  private static boolean isUuid(String value) {
    if (value == null || !UUID_PATTERN.matcher(value).matches()) {
      return false;
    }
    check(!"00000000-0000-0000-0000-000000000000".equals(value));
    return true;
  }

  private static boolean isDate(String value) {
    if (value == null || !DATE_PATTERN.matcher(value).matches()) {
      return false;
    }
    try {
      LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE);
      return true;
    } catch (DateTimeParseException ex) {
      return false;
    }
  }

  private static boolean safe(String value, int maxLength) {
    return value != null && !value.isEmpty() && value.length() <= maxLength
        && SAFE_TEXT.matcher(value).matches();
  }

  private static boolean finite(double value) {
    return !Double.isNaN(value) && !Double.isInfinite(value);
  }

  private static void accepted(Boolean value) {
    check(Boolean.TRUE.equals(value));
  }

  public static void consent(CloudDtos.ConsentRequest request) {
    check(request != null && request.accepted != null);
    check(POLICY_VERSION.equals(request.policyVersion));
  }

  public static void save(CloudDtos.SaveRequest request) {
    check(request != null);
    check(isUuid(request.operationId));
    check(request.expectedRevision != null && request.expectedRevision >= 0);
    profile(request.profile);
  }

  public static void importRequest(CloudDtos.ImportRequest request) {
    check(request != null);
    check(Boolean.TRUE.equals(request.ownershipConfirmed));
    save(request);
  }

  public static void profile(CloudDtos.CloudProfile p) {
    check(p != null);
    check(isUuid(p.id));
    check(Integer.valueOf(1).equals(p.fetusCount) || Integer.valueOf(2).equals(p.fetusCount));
    check(safe(p.chorionicity, 32));
    check("active".equals(p.state) || "archived".equals(p.state));
    check(listSize(p.records, 200) && listSize(p.basisHistory, 50) && listSize(p.recordHistory, 500));
    check(listSize(p.observations, 200) && listSize(p.appointments, 100));
    basis(p.basis);
    if (p.basis != null) {
      check(p.basis.id.equals(p.id));
    }
    for (CloudDtos.MeasurementSession record : all(p.records, p.recordHistory)) {
      measurement(record, p.id);
    }
    for (CloudDtos.SavedBasis basis : p.basisHistory) {
      basis(basis);
      check(p.id.equals(basis.id));
    }
    Set<String> observationIds = new HashSet<String>();
    for (CloudDtos.CloudObservation observation : p.observations) {
      observation(observation, p.id);
      check(observationIds.add(observation.id));
      check(observation.supersedesId == null || observationIds.contains(observation.supersedesId));
    }
    Set<String> appointmentIds = new HashSet<String>();
    for (CloudDtos.CloudAppointment appointment : p.appointments) {
      appointment(appointment, p.id);
      check(appointmentIds.add(appointment.id));
    }
  }

  private static boolean listSize(List<?> list, int limit) {
    return list != null && list.size() <= limit;
  }

  private static <T> List<T> all(List<T> first, List<T> second) {
    List<T> result = new ArrayList<T>(first.size() + second.size());
    result.addAll(first);
    result.addAll(second);
    return result;
  }

  private static void basis(CloudDtos.SavedBasis basis) {
    if (basis == null) {
      return;
    }
    check(isUuid(basis.id));
    check(METHODS.contains(basis.method));
    check(isDate(basis.lmpEquivalent) && isDate(basis.edd));
    if ("LMP".equals(basis.method)) {
      check(isDate(basis.anchorDate));
    } else if ("EDD".equals(basis.method)) {
      check(isDate(basis.anchorDate));
    } else if ("IVF".equals(basis.method)) {
      check(isDate(basis.anchorDate));
    } else if ("CRL".equals(basis.method)) {
      check(isDate(basis.anchorDate));
    } else {
      check("KNOWN_GA".equals(basis.method));
    }
    check(referenceIds(basis.referenceIds) && warnings(basis.warnings));
    basisInput(basis.input, basis.method);
    check(basis.revisionId == null || safe(basis.revisionId, 128));
    check(basis.createdAt == null || safe(basis.createdAt, 40));
  }

  private static void basisInput(CloudDtos.BasisInput input, String method) {
    check(input != null && BASIS_INPUT_METHODS.contains(input.method));
    check(input.method.equals(method));
    check(isDate(input.date));
    boolean ivf = "IVF".equals(method);
    boolean crl = "CRL".equals(method);
    boolean known = "KNOWN_GA".equals(method);
    check((input.embryoAgeDays != null) == ivf);
    check((input.crlMm != null) == crl);
    check((input.weeks != null) == known && (input.days != null) == known);
    if (input.embryoAgeDays != null) {
      check(input.embryoAgeDays >= 0 && input.embryoAgeDays <= 42);
    }
    if (input.crlMm != null) {
      check(finite(input.crlMm) && input.crlMm > 0 && input.crlMm < 200);
    }
    if (input.weeks != null && input.days != null) {
      check(input.weeks >= 0 && input.weeks <= 42 && input.days >= 0 && input.days <= 6);
    }
  }

  private static boolean referenceIds(List<String> ids) {
    if (ids == null || ids.size() > 32) {
      return false;
    }
    for (String id : ids) {
      if (!safe(id, 128)) {
        return false;
      }
    }
    return true;
  }

  private static boolean warnings(List<String> warnings) {
    if (warnings == null || warnings.size() > 32) {
      return false;
    }
    for (String warning : warnings) {
      if (warning == null || warning.length() > 128) {
        return false;
      }
    }
    return true;
  }

  private static void measurement(CloudDtos.MeasurementSession record, String profileId) {
    check(record != null);
    check(isUuid(record.id) && profileId.equals(record.profileId));
    check(record.fetus == null || FETUSES.contains(record.fetus));
    check(isDate(record.date));
    check(record.gaDays != null && record.gaDays >= 0 && record.gaDays <= 300);
    check(STANDARDS.contains(record.standard));
    check(record.measurements != null);
    check(record.measurements.size() <= MEASUREMENTS.size());
    for (Map.Entry<String, Double> entry : record.measurements.entrySet()) {
      String metric = entry.getKey();
      Double value = entry.getValue();
      check(MEASUREMENTS.contains(metric) && value != null && finite(value) && value > 0 && value < 100);
    }
    check(record.efwGrams == null || (finite(record.efwGrams) && record.efwGrams > 0 && record.efwGrams < 10000));
    check(record.reportedEfwGrams == null
        || (record.reportedEfwGrams >= 0 && record.reportedEfwGrams <= 10000));
    check(safe(record.formulaVersion, 128) && safe(record.referenceVersion, 128));
    check(record.basisRevisionId == null || safe(record.basisRevisionId, 128));
    check(record.revision == null || (record.revision >= 1 && record.revision <= 1000000));
    if (record.rawInputs != null) {
      check(record.rawInputs.size() <= RAW_METRICS.size());
      for (Map.Entry<String, CloudDtos.RawInput> entry : record.rawInputs.entrySet()) {
        CloudDtos.RawInput input = entry.getValue();
        check(RAW_METRICS.contains(entry.getKey()) && input != null);
        check(safe(input.value, 32) && ("cm".equals(input.unit) || "mm".equals(input.unit)));
      }
    }
  }

  private static void observation(CloudDtos.CloudObservation observation, String profileId) {
    check(observation != null && isUuid(observation.id));
    check(profileId.equals(observation.profileId));
    check(observation.tool != null && !"age".equals(observation.tool) && safe(observation.tool, 64));
    check(isDate(observation.date));
    check(observation.gaDays == null || (observation.gaDays >= 0 && observation.gaDays <= 300));
    check(observation.fetus == null || FETUSES.contains(observation.fetus));
    check("cm".equals(observation.unit) || "mm".equals(observation.unit));
    check(observation.raw != null && !observation.raw.isEmpty() && observation.raw.size() <= 16);
    for (Map.Entry<String, String> entry : observation.raw.entrySet()) {
      check(OBS_RAW_KEYS.contains(entry.getKey()));
      check(entry.getValue() != null && entry.getValue().length() <= 64);
      check(!entry.getKey().equalsIgnoreCase("dob"));
    }
    check(observation.normalized != null && observation.normalized.size() <= 16);
    for (Map.Entry<String, Double> entry : observation.normalized.entrySet()) {
      check(OBS_NORMALIZED_KEYS.contains(entry.getKey()) && entry.getValue() != null);
      check(finite(entry.getValue()));
    }
    check(safe(observation.status, 32) && safe(observation.formulaId, 128));
    check(observation.createdAt == null || safe(observation.createdAt, 40));
    check(observation.revision == null || (observation.revision >= 1 && observation.revision <= 1000000));
    check(observation.supersedesId == null || isUuid(observation.supersedesId));
    check(referenceIds(observation.referenceIds));
  }

  private static void appointment(CloudDtos.CloudAppointment appointment, String profileId) {
    check(appointment != null && isUuid(appointment.id));
    check(profileId.equals(appointment.profileId));
    check("antenatal_visit".equals(appointment.kind));
    check(isDate(appointment.date));
    check(appointment.time == null || TIME_PATTERN.matcher(appointment.time).matches());
    check(APPOINTMENT_STATUSES.contains(appointment.status));
    check(appointment.revision != null && appointment.revision >= 1 && appointment.revision <= 1000000);
  }
}
