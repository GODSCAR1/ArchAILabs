const admin = db.getSiblingDB("admin");
try {
  admin.runCommand({ replSetGetStatus: 1 });
} catch (error) {
  if (error.code !== 94) throw error;
  const result = admin.runCommand({
    replSetInitiate: { _id: "rs0", members: [{ _id: 0, host: "mongo:27017" }] }
  });
  if (!result.ok) {
    quit(1);
  }
}
quit(admin.runCommand({ hello: 1 }).isWritablePrimary ? 0 : 1);
