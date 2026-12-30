/// The two Combine names that this package uses, so its tests also run on Linux.
/// Apple platforms always use the system framework.
public protocol ObservableObject: AnyObject {}

@propertyWrapper
public struct Published<Value> {
    public var wrappedValue: Value
    public init(wrappedValue: Value) { self.wrappedValue = wrappedValue }
}
