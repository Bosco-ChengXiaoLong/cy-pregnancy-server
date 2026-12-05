package com.chunyu.pregnancy.health;

import static org.assertj.core.api.Assertions.*;

import com.chunyu.pregnancy.common.exception.BizException;
import com.chunyu.pregnancy.health.dto.CloudDtos;
import com.chunyu.pregnancy.health.validate.RecordValidator;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 严格字段白名单、关联和冻结结构的纯单元测试；全部使用虚构数据。 */
class RecordValidatorTest {
  private static final String OWNER = "11111111-1111-4111-8111-111111111111";
  private static final String RECORD = "22222222-2222-4222-8222-222222222222";
  private static final String BASIS = "33333333-3333-4333-8333-333333333333";
  private final ObjectMapper json = new ObjectMapper()
      .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

  @Test
  void frozenProfileIsAcceptedAndSerializationRoundTrips() throws Exception {
    CloudDtos.CloudProfile profile = validProfile();
    RecordValidator.profile(profile);
    String serialized = json.writeValueAsString(profile);
    assertThat(serialized).doesNotContain("label", "name", "location", "note", "reminder", "dob");
    CloudDtos.CloudProfile restored = json.readValue(serialized, CloudDtos.CloudProfile.class);
    RecordValidator.profile(restored);
    assertThat(restored.appointments.get(0).kind).isEqualTo("antenatal_visit");
  }

  @Test
  void unknownAndExcludedFieldsAreRejectedInsteadOfPassedThrough() throws Exception {
    String raw = json.writeValueAsString(validProfile());
    for (String forbidden : Arrays.asList("label", "name", "location", "note", "reminder", "dob")) {
      String poisoned = raw.replace("{\"id\":", "{\"" + forbidden + "\":\"leak\",\"id\":");
      assertThatThrownBy(() -> json.readValue(poisoned, CloudDtos.CloudProfile.class))
          .isInstanceOf(com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException.class);
    }
  }

  @Test
  void foreignChildProfileIdAndNonFiniteNumbersAreRejected() {
    CloudDtos.CloudProfile profile = validProfile();
    profile.observations.get(0).profileId = "44444444-4444-4444-8444-444444444444";
    assertInvalid(profile);
    profile = validProfile();
    profile.records.get(0).measurements.put("HC", Double.NaN);
    assertInvalid(profile);
    profile = validProfile();
    profile.appointments.get(0).kind = "birth";
    assertInvalid(profile);
  }

  @Test
  void ageToolDobAndFreeTextAreRejected() {
    CloudDtos.CloudProfile profile = validProfile();
    profile.observations.get(0).tool = "age";
    assertInvalid(profile);
    profile = validProfile();
    profile.observations.get(0).raw.put("dob", "1990-01-01");
    assertInvalid(profile);
    profile = validProfile();
    profile.observations.get(0).raw.put("note", "free text");
    assertInvalid(profile);
  }

  @Test
  void oversizedCollectionsAreRejectedBeforePersistence() {
    CloudDtos.CloudProfile profile = validProfile();
    List<CloudDtos.CloudObservation> many = new ArrayList<CloudDtos.CloudObservation>();
    for (int i = 0; i < 201; i++) {
      many.add(profile.observations.get(0));
    }
    profile.observations = many;
    assertInvalid(profile);
  }

  private static void assertInvalid(CloudDtos.CloudProfile profile) {
    assertThatThrownBy(() -> RecordValidator.profile(profile))
        .isInstanceOfSatisfying(BizException.class,
            ex -> assertThat(ex.getStatus()).isEqualTo(422));
  }

  private static CloudDtos.CloudProfile validProfile() {
    CloudDtos.CloudProfile p = new CloudDtos.CloudProfile();
    p.id = OWNER;
    p.fetusCount = 1;
    p.chorionicity = "unknown";
    p.state = "active";
    p.basis = new CloudDtos.SavedBasis();
    p.basis.id = OWNER;
    p.basis.method = "LMP";
    p.basis.anchorDate = "2025-01-01";
    p.basis.lmpEquivalent = "2025-01-01";
    p.basis.edd = "2025-10-08";
    p.basis.createdAt = "2025-01-10T00:00:00Z";
    p.basis.referenceIds = Collections.singletonList("gestation-lmp-v1");
    p.basis.warnings = Collections.emptyList();
    p.basis.input = new CloudDtos.BasisInput();
    p.basis.input.method = "LMP";
    p.basis.input.date = "2025-01-01";
    p.records = Collections.singletonList(measurement(OWNER));
    p.basisHistory = Collections.emptyList();
    p.recordHistory = Collections.emptyList();
    p.observations = Collections.singletonList(observation(OWNER));
    p.appointments = Collections.singletonList(appointment(OWNER));
    return p;
  }

  private static CloudDtos.MeasurementSession measurement(String profileId) {
    CloudDtos.MeasurementSession record = new CloudDtos.MeasurementSession();
    record.id = RECORD;
    record.profileId = profileId;
    record.date = "2025-03-01";
    record.gaDays = 60;
    record.standard = "INTERGROWTH";
    Map<String, Double> values = new LinkedHashMap<String, Double>();
    values.put("CRL", 2.5);
    record.measurements = values;
    record.efwGrams = null;
    record.formulaVersion = "MEASUREMENTS_ONLY_V1";
    record.referenceVersion = "test-v1";
    record.fetus = "singleton";
    return record;
  }

  private static CloudDtos.CloudObservation observation(String profileId) {
    CloudDtos.CloudObservation observation = new CloudDtos.CloudObservation();
    observation.id = "55555555-5555-4555-8555-555555555555";
    observation.profileId = profileId;
    observation.tool = "biometry";
    observation.date = "2025-03-01";
    observation.gaDays = 60;
    observation.fetus = "singleton";
    observation.raw = new LinkedHashMap<String, String>();
    observation.raw.put("value", "2.5");
    observation.unit = "cm";
    observation.normalized = new LinkedHashMap<String, Double>();
    observation.normalized.put("value", 2.5);
    observation.status = "ready";
    observation.formulaId = "TEST_V1";
    observation.referenceIds = Collections.emptyList();
    observation.createdAt = "2025-03-01T00:00:00Z";
    observation.revision = 1;
    return observation;
  }

  private static CloudDtos.CloudAppointment appointment(String profileId) {
    CloudDtos.CloudAppointment appointment = new CloudDtos.CloudAppointment();
    appointment.id = "66666666-6666-4666-8666-666666666666";
    appointment.profileId = profileId;
    appointment.kind = "antenatal_visit";
    appointment.date = "2025-04-01";
    appointment.time = "08:30";
    appointment.status = "planned";
    appointment.revision = 1;
    return appointment;
  }
}
