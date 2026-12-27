package org.openfitnessframework.off.deploy.cli.pack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The reader and the published schema accept and refuse the same descriptors (AC-1, AC-2). */
class DescriptorTest {

  private static final String REQUIRED =
      "'formatVersion':1,'name':'a/b','version':'1.0.0','minimumOfeVersion':'0.3.0'";

  private static boolean schemaAccepts(String json) throws IOException {
    Schema schema =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(Descriptor.schema());
    return schema.validate(json, InputFormat.JSON).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{REQUIRED,'plugin':'p.jar'}",
        "{REQUIRED,'artifacts':'a-1.0+x.tar.gz'}",
        "{REQUIRED,'$schema':'https://x','plugin':'p.jar','artifacts':'a.tar.gz',"
            + "'definitions':['one.json','two.json'],'profiles':['top/profiles/x.json']}",
        "{REQUIRED,'plugin':'p.jar','definitions':[],'profiles':[]}",
        "{'formatVersion':1,'name':'a-b/c.d_e','version':'1.0.0-rc.1','minimumOfeVersion':'0.3.0',"
            + "'plugin':'p.jar'}",
      })
  void accepted(String text) throws Exception {
    String json = text.replace("REQUIRED", REQUIRED).replace('\'', '"');
    assertThat(schemaAccepts(json)).as("schema").isTrue();
    assertThat(Descriptor.parse(TestPack.bytes(json)).name()).isNotNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "[]",
        "{REQUIRED}",
        "{REQUIRED,'definitions':['one.json']}",
        "{REQUIRED,'plugin':'p.jar','other':1}",
        "{REQUIRED,'plugin':'p.jar','profiles':['x.json']}",
        "{REQUIRED,'plugin':'p.zip'}",
        "{REQUIRED,'plugin':'../p.jar'}",
        "{REQUIRED,'plugin':7}",
        "{REQUIRED,'plugin':['p.jar']}",
        "{REQUIRED,'artifacts':'a.zip'}",
        "{REQUIRED,'artifacts':'d/a.tar.gz'}",
        "{REQUIRED,'plugin':'p.jar','definitions':'one.json'}",
        "{REQUIRED,'plugin':'p.jar','definitions':['one.json','one.json']}",
        "{REQUIRED,'plugin':'p.jar','definitions':['one.yaml']}",
        "{REQUIRED,'plugin':'p.jar','definitions':[1]}",
        "{REQUIRED,'artifacts':'a.tar.gz','profiles':['/x.json']}",
        "{REQUIRED,'artifacts':'a.tar.gz','profiles':['a/../x.json']}",
        "{REQUIRED,'artifacts':'a.tar.gz','profiles':['a//x.json']}",
        "{REQUIRED,'$schema':1,'plugin':'p.jar'}",
        "{'formatVersion':2,'name':'a/b','version':'1.0.0','minimumOfeVersion':'0.3.0','plugin':'p.jar'}",
        "{'formatVersion':'1','name':'a/b','version':'1.0.0','minimumOfeVersion':'0.3.0','plugin':'p.jar'}",
        "{'name':'a/b','version':'1.0.0','minimumOfeVersion':'0.3.0','plugin':'p.jar'}",
        "{'formatVersion':1,'name':'b','version':'1.0.0','minimumOfeVersion':'0.3.0','plugin':'p.jar'}",
        "{'formatVersion':1,'name':'a/b.git','version':'1.0.0','minimumOfeVersion':'0.3.0','plugin':'p.jar'}",
        "{'formatVersion':1,'name':'a/b','version':'v1.0.0','minimumOfeVersion':'0.3.0','plugin':'p.jar'}",
        "{'formatVersion':1,'name':'a/b','version':'1.0.0-a..b','minimumOfeVersion':'0.3.0','plugin':'p.jar'}",
        "{'formatVersion':1,'name':'a/b','version':'1.0.0','minimumOfeVersion':'0.3.0-rc','plugin':'p.jar'}",
        "{'formatVersion':1,'name':'a/b','version':'1.0.0','plugin':'p.jar'}",
        "{'formatVersion':1,'version':'1.0.0','minimumOfeVersion':'0.3.0','plugin':'p.jar'}",
      })
  void refused(String text) throws Exception {
    String json = text.replace("REQUIRED", REQUIRED).replace('\'', '"');
    assertThat(schemaAccepts(json)).as("schema").isFalse();
    assertThatThrownBy(() -> Descriptor.parse(TestPack.bytes(json)))
        .isInstanceOf(Descriptor.InvalidException.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{REQUIRED,'plugin':'p.jar','plugin':'q.jar'}",
        "{REQUIRED,'plugin':'p.jar','definitions':['off-deploy-pack.json']}",
        "not json",
      })
  void refusedByTheReaderAlone(String text) {
    // a schema cannot say these: duplicate members, one file for two purposes, no JSON at all
    String json = text.replace("REQUIRED", REQUIRED).replace('\'', '"');
    assertThatThrownBy(() -> Descriptor.parse(TestPack.bytes(json)))
        .isInstanceOf(Descriptor.InvalidException.class);
  }
}
